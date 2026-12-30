import groovy.json.JsonOutput
import org.enterprise.cicd.KubernetesDeploy

/**
 * Controlled DEV deployment with a Keycloak client-credentials callback.
 * The control plane remains the deployment lifecycle authority.
 */
def call(Map config = [:]) {
    ['imageRepository', 'imageReference', 'deploymentExecutionId'].each { field ->
        if (!config.get(field)?.toString()?.trim()) {
            error("Missing required DEV deployment parameter: ${field}")
        }
    }

    String imageRepository = config.imageRepository.toString().trim()
    String imageReference = config.imageReference.toString().trim()

    if (!(imageReference ==~ /[a-z0-9.-]+(\/[a-z0-9._-]+)+@sha256:[0-9a-f]{64}/)) {
        error('DEV deployment requires an immutable SHA-256 image reference.')
    }
    if (!imageReference.startsWith("${imageRepository}@")) {
        error('Image reference does not match the configured image repository.')
    }

    String callbackUrl = config.get('callbackUrl', env.DEPLOYMENT_CALLBACK_URL ?: '').toString().trim()
    if (!callbackUrl) {
        error('Missing callbackUrl or DEPLOYMENT_CALLBACK_URL.')
    }

    String keycloakRealmUrl = config.get(
            'keycloakRealmUrl',
            env.KEYCLOAK_REALM_URL ?: 'http://localhost:8180/realms/deployment-approval'
    ).toString().trim().replaceAll('/+$', '')
    String keycloakClientId = config.get(
            'keycloakClientId',
            env.KEYCLOAK_CLIENT_ID ?: 'jenkins-deployment-callback'
    ).toString().trim()
    String callbackCredentialsId = config.get(
            'callbackCredentialsId',
            'keycloak-jenkins-client-secret'
    ).toString().trim()

    if (!keycloakRealmUrl.startsWith('https://') && !keycloakRealmUrl.startsWith('http://')) {
        error('KEYCLOAK_REALM_URL must be an absolute HTTP(S) URL.')
    }
    if (!keycloakClientId || !callbackCredentialsId) {
        error('Keycloak client ID and client-secret credential ID are required.')
    }

    Map deploymentResult = [:]
    String finalResult = 'SUCCESS'
    String failureReason = ''
    Throwable deploymentFailure = null

    try {
        stage('DEV Deployment') {
            echo 'Starting controlled DEV deployment'
            echo "Deployment execution ID: ${config.deploymentExecutionId}"
            echo "Image reference: ${imageReference}"

            deploymentResult = new KubernetesDeploy(this).run([
                    workingDirectory: config.get('workingDirectory', '.'),
                    manifestDirectory: config.get('manifestDirectory', 'k8s/dev'),
                    deploymentFile: config.get('deploymentFile', 'deployment.yaml'),
                    serviceFile: config.get('serviceFile', 'service.yaml'),
                    environmentName: 'dev',
                    namespace: 'dev',
                    allowInitialDeployment: false,
                    deploymentName: config.get('deploymentName', 'cicd-demo'),
                    serviceName: config.get('serviceName', 'cicd-demo'),
                    containerName: config.get('containerName', 'cicd-demo'),
                    expectedContext: config.get('expectedContext', 'jenkins-dev'),
                    kubeconfigCredentialsId: config.get('kubeconfigCredentialsId', 'jenkins-dev-kubeconfig'),
                    imageRepository: imageRepository,
                    imageReference: imageReference,
                    expectedReplicas: config.get('expectedReplicas', 2),
                    timeoutMinutes: config.get('timeoutMinutes', 10),
                    rolloutTimeoutSeconds: config.get('rolloutTimeoutSeconds', 300),
                    healthCheckPort: config.get('healthCheckPort', 18081)
            ]) ?: [:]
        }
    } catch (Throwable ex) {
        deploymentFailure = ex
        finalResult = currentBuild.currentResult == 'ABORTED' ? 'ABORTED' : 'FAILURE'
        failureReason = ex.getMessage() ?: ex.getClass().getSimpleName()

        deploymentResult = [
                previousImage: ex.hasProperty('previousImage') ? ex.previousImage : null,
                rollbackPerformed: ex.hasProperty('rollbackPerformed') ? ex.rollbackPerformed : false,
                rollbackSucceeded: ex.hasProperty('rollbackSucceeded') ? ex.rollbackSucceeded : null,
                readyReplicas: ex.hasProperty('readyReplicas') ? ex.readyReplicas : null,
                availableReplicas: ex.hasProperty('availableReplicas') ? ex.availableReplicas : null
        ]
    }

    Map payload = [
            deploymentExecutionId: config.deploymentExecutionId.toString(),
            result: finalResult,
            buildNumber: env.BUILD_NUMBER?.isLong() ? env.BUILD_NUMBER.toLong() : null,
            buildUrl: env.BUILD_URL,
            failureReason: failureReason ?: null,
            imageReference: imageReference,
            previousImageReference: deploymentResult.previousImage,
            rollbackPerformed: deploymentResult.rollbackPerformed == true,
            rollbackSucceeded: deploymentResult.rollbackSucceeded,
            readyReplicas: deploymentResult.readyReplicas,
            availableReplicas: deploymentResult.availableReplicas
    ]

    String jsonPayload = JsonOutput.toJson(payload)
    Throwable callbackFailure = null

    try {
        withCredentials([string(
                credentialsId: callbackCredentialsId,
                variable: 'KEYCLOAK_CLIENT_SECRET'
        )]) {
            withEnv([
                    "KEYCLOAK_REALM_URL=${keycloakRealmUrl}",
                    "KEYCLOAK_CLIENT_ID=${keycloakClientId}",
                    "DEPLOYMENT_CALLBACK_ENDPOINT=${callbackUrl}",
                    "DEPLOYMENT_CALLBACK_BODY=${jsonPayload}"
            ]) {
                powershell(script: '''
$ErrorActionPreference = 'Stop'

$tokenUri = "$($env:KEYCLOAK_REALM_URL)/protocol/openid-connect/token"
$tokenBody = @{
    grant_type    = 'client_credentials'
    client_id     = $env:KEYCLOAK_CLIENT_ID
    client_secret = $env:KEYCLOAK_CLIENT_SECRET
}

Write-Host 'Requesting a short-lived Keycloak access token.'
$tokenResponse = Invoke-RestMethod `
    -Method Post `
    -Uri $tokenUri `
    -ContentType 'application/x-www-form-urlencoded' `
    -Body $tokenBody

$accessToken = $tokenResponse.access_token
if ([string]::IsNullOrWhiteSpace($accessToken)) {
    throw 'Keycloak did not return an access token.'
}

$jwtParts = $accessToken.Split('.')
if ($jwtParts.Length -ne 3) {
    throw 'Keycloak returned a token that is not a JWT.'
}

$headers = @{
    Authorization = "Bearer $accessToken"
}

$maxAttempts = 3
for ($attempt = 1; $attempt -le $maxAttempts; $attempt++) {
    try {
        Invoke-RestMethod `
            -Method Post `
            -Uri $env:DEPLOYMENT_CALLBACK_ENDPOINT `
            -Headers $headers `
            -ContentType 'application/json' `
            -Body $env:DEPLOYMENT_CALLBACK_BODY | Out-Null

        Write-Host 'Deployment completion callback accepted by control plane.'
        break
    }
    catch {
        $statusCode = 0
        if ($null -ne $_.Exception.Response) {
            try {
                $statusCode = [int]$_.Exception.Response.StatusCode
            }
            catch {
                $statusCode = 0
            }
        }

        $retryable = ($statusCode -eq 0 -or $statusCode -eq 429 -or $statusCode -ge 500)
        if (-not $retryable -or $attempt -eq $maxAttempts) {
            throw "Deployment callback failed. HTTP status: $statusCode. $($_.Exception.Message)"
        }

        $delaySeconds = [Math]::Pow(2, $attempt)
        Write-Host "Callback attempt $attempt failed (HTTP $statusCode); retrying in $delaySeconds seconds."
        Start-Sleep -Seconds $delaySeconds
    }
}
''')
            }
        }
    } catch (Throwable ex) {
        callbackFailure = ex
    }

    if (callbackFailure != null) {
        if (deploymentFailure != null) {
            echo "WARNING: Deployment failed and its completion callback also failed: ${callbackFailure.getMessage()}"
        } else {
            error("Deployment completed, but the control-plane callback failed: ${callbackFailure.getMessage()}")
        }
    }

    if (deploymentFailure != null) {
        throw deploymentFailure
    }

    return deploymentResult
}
