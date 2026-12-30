package org.enterprise.cicd

class DeploymentFailureException extends RuntimeException implements Serializable {
    final String previousImage
    final boolean rollbackPerformed
    final Boolean rollbackSucceeded

    DeploymentFailureException(String message, Throwable cause, String previousImage,
                               boolean rollbackPerformed, Boolean rollbackSucceeded) {
        super(message, cause)
        this.previousImage = previousImage
        this.rollbackPerformed = rollbackPerformed
        this.rollbackSucceeded = rollbackSucceeded
    }
}
