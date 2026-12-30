
import org.enterprise.cicd.KubernetesDeploy

def call(Map config = [:]) {

    // Validate mandatory deployment inputs.
    def requiredFields = [
            'imageRepository',
            'imageReference',
            'deploymentExecutionId'
    ]

    requiredFields.each { field ->
        if (!config.get(field)?.toString()?.trim()) {
            error("Missing required DEV deployment parameter: ${field}")
        }
    }

    // Enforce immutable SHA-256 image references.
    def imageRepository = config.imageRepository.toString().trim()
    def imageReference = config.imageReference.toString().trim()

    if (!(imageReference ==~
            /[a-z0-9.-]+(\/[a-z0-9._-]+)+@sha256:[0-9a-f]{64}/)) {
        error('DEV deployment requires an immutable SHA-256 image reference.')
    }

    if (!imageReference.startsWith("${imageRepository}@")) {
        error('Image reference does not match the configured image repository.')
    }

    def deployment = new KubernetesDeploy(this)

    stage('DEV Deployment') {

        echo 'Starting controlled DEV deployment'
        echo "Deployment execution ID: ${config.deploymentExecutionId}"
        echo "Image reference: ${imageReference}"

        def result = deployment.run([

                // Application repository checkout directory.
                workingDirectory: config.get('workingDirectory', '.'),

                // Kubernetes manifests.
                manifestDirectory: config.get('manifestDirectory', 'k8s/dev'),
                deploymentFile: config.get('deploymentFile', 'deployment.yaml'),
                serviceFile: config.get('serviceFile', 'service.yaml'),

                // Environment protection.
                environmentName: 'dev',
                namespace: 'dev',
                allowInitialDeployment: false,

                // Kubernetes resources.
                deploymentName: config.get('deploymentName', 'cicd-demo'),
                serviceName: config.get('serviceName', 'cicd-demo'),
                containerName: config.get('containerName', 'cicd-demo'),

                // Dedicated Jenkins Kubernetes identity.
                expectedContext: config.get('expectedContext', 'jenkins-dev'),
                kubeconfigCredentialsId: config.get(
                        'kubeconfigCredentialsId',
                        'jenkins-dev-kubeconfig'
                ),

                // Immutable container image.
                imageRepository: imageRepository,
                imageReference: imageReference,

                // Deployment configuration.
                expectedReplicas: config.get('expectedReplicas', 2),
                timeoutMinutes: config.get('timeoutMinutes', 10),
                rolloutTimeoutSeconds: config.get('rolloutTimeoutSeconds', 300),
                healthCheckPort: config.get('healthCheckPort', 18081)
        ])

        echo "DEV deployment completed for execution: ${config.deploymentExecutionId}"

        return result
    }
}
