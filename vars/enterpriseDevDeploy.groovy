import org.enterprise.cicd.KubernetesDeploy

/**
 * Controlled DEV deployment with an authenticated, terminal callback to the
 * Spring Boot control plane. The control plane remains the lifecycle authority.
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
    if (!callbackUrl) error('Missing DEPLOYMENT_CALLBACK_URL.')
    String callbackCredentialsId = config.get('callbackCredentialsId', 'deployment-callback-token').toString()

    Map deploymentResult = null
    String finalResult = 'SUCCESS'
    String failureReason = ''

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
            ])
        }
    } catch (Throwable deploymentFailure) {
        finalResult = currentBuild.currentResult == 'ABORTED' ? 'ABORTED' : 'FAILURE'
        failureReason = deploymentFailure.getMessage() ?: deploymentFailure.getClass().getSimpleName()
        deploymentResult = [
                previousImage: deploymentFailure.hasProperty('previousImage') ? deploymentFailure.previousImage : null,
                rollbackPerformed: deploymentFailure.hasProperty('rollbackPerformed') ? deploymentFailure.rollbackPerformed : null,
                rollbackSucceeded: deploymentFailure.hasProperty('rollbackSucceeded') ? deploymentFailure.rollbackSucceeded : null
        ]
        throw deploymentFailure
    } finally {
        Map payload = [
                deploymentExecutionId: config.deploymentExecutionId.toString(),
                result: finalResult,
                buildNumber: env.BUILD_NUMBER?.toLong(),
                buildUrl: env.BUILD_URL,
                failureReason: failureReason,
                imageReference: imageReference,
                previousImageReference: deploymentResult?.previousImage,
                rollbackPerformed: deploymentResult?.containsKey('rollbackPerformed') ? deploymentResult.rollbackPerformed : false,
                rollbackSucceeded: deploymentResult?.rollbackSucceeded,
                readyReplicas: deploymentResult?.readyReplicas,
                availableReplicas: deploymentResult?.availableReplicas
        ]

        String jsonPayload = groovy.json.JsonOutput.toJson(payload)
        withCredentials([string(credentialsId: callbackCredentialsId, variable: 'DEPLOYMENT_CALLBACK_TOKEN')]) {
            withEnv(["DEPLOYMENT_CALLBACK_ENDPOINT=${callbackUrl}", "DEPLOYMENT_CALLBACK_BODY=${jsonPayload}"]) {
                powershell(script: '''
$ErrorActionPreference = 'Stop'
$headers = @{ Authorization = "Bearer $env:DEPLOYMENT_CALLBACK_TOKEN" }
Invoke-RestMethod -Method Post -Uri $env:DEPLOYMENT_CALLBACK_ENDPOINT `
    -Headers $headers -ContentType 'application/json' -Body $env:DEPLOYMENT_CALLBACK_BODY | Out-Null
Write-Host 'Deployment completion callback accepted by control plane.'
''')
            }
        }
    }

    return deploymentResult
}
