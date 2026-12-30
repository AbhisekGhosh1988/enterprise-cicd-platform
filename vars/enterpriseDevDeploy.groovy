
import org.enterprise.cicd.KubernetesDeploy

def call(Map config = [:]) {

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

    def deployment = new KubernetesDeploy(this)

    stage('DEV Deployment') {

        echo 'Starting controlled DEV deployment'
        echo "Deployment execution ID: ${config.deploymentExecutionId}"
        echo "Image reference: ${config.imageReference}"

        return deployment.run([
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
                kubeconfigCredentialsId: config.get(
                        'kubeconfigCredentialsId',
                        'jenkins-dev-kubeconfig'
                ),

                imageRepository: config.imageRepository,
                imageReference: config.imageReference,

                expectedReplicas: config.get('expectedReplicas', 2),
                timeoutMinutes: config.get('timeoutMinutes', 10),
                rolloutTimeoutSeconds: config.get('rolloutTimeoutSeconds', 300),
                healthCheckPort: config.get('healthCheckPort', 18081)
        ])
    }
}
