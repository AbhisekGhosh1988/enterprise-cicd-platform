package org.enterprise.cicd

/**
 * Carries deployment and recovery metadata to the Shared Library callback.
 */
class DeploymentFailureException extends RuntimeException implements Serializable {
    final String previousImage
    final boolean rollbackPerformed
    final Boolean rollbackSucceeded
    final Integer readyReplicas
    final Integer availableReplicas

    DeploymentFailureException(
            String message,
            Throwable cause,
            String previousImage,
            boolean rollbackPerformed,
            Boolean rollbackSucceeded,
            Integer readyReplicas,
            Integer availableReplicas
    ) {
        super(message, cause)
        this.previousImage = previousImage
        this.rollbackPerformed = rollbackPerformed
        this.rollbackSucceeded = rollbackSucceeded
        this.readyReplicas = readyReplicas
        this.availableReplicas = availableReplicas
    }
}
