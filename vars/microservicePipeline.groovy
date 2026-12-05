def call(Map config) {
    // config: serviceName, serviceDir, ecrRepo, manifestFile,
    //         awsRegion, accountId, gitRepo, gitBranch
    pipeline {
        agent any

        environment {
            REGISTRY  = "${env.ECR_REGISTRY ?: config.accountId + '.dkr.ecr.' + config.awsRegion + '.amazonaws.com'}"
            IMAGE     = "${REGISTRY}/${config.ecrRepo}"
            IMAGE_TAG = "${env.BUILD_NUMBER}"
        }

        stages {
            stage('Build Image') {
                steps {
                    dir(config.serviceDir) {
                        sh "docker build -t ${IMAGE}:${IMAGE_TAG} ."
                    }
                }
            }

            stage('Scan Image') {
                steps {
                    sh "trivy image --scanners vuln --timeout 20m --severity HIGH,CRITICAL --exit-code 0 ${IMAGE}:${IMAGE_TAG}"
                }
            }

            stage('Push Image') {
                steps {
                    withCredentials([[$class: 'AmazonWebServicesCredentialsBinding',
                                      credentialsId: 'aws-credentials']]) {
                        sh """
                            aws ecr get-login-password --region ${config.awsRegion} | \
                              docker login --username AWS --password-stdin ${REGISTRY}
                            docker push ${IMAGE}:${IMAGE_TAG}
                        """
                    }
                }
            }

            stage('Delete Image Locally') {
                steps {
                    sh "docker rmi ${IMAGE}:${IMAGE_TAG} || true"
                }
            }

            stage('Update Manifests') {
                steps {
                    sh """
                        sed -i 's|image: .*${config.ecrRepo}:.*|image: ${IMAGE}:${IMAGE_TAG}|' k8s/${config.manifestFile}
                    """
                }
            }

            stage('Push Manifests') {
                steps {
                    withCredentials([usernamePassword(credentialsId: 'github-credentials',
                                                      usernameVariable: 'GIT_USER',
                                                      passwordVariable: 'GIT_TOKEN')]) {
                        sh """
                            git config user.email "jenkins@clouddevops.local"
                            git config user.name "jenkins"
                            git add k8s/${config.manifestFile}
                            git commit -m "Update ${config.serviceName} image to ${IMAGE_TAG}" || echo "No changes"
                            if git fetch https://\${GIT_USER}:\${GIT_TOKEN}@${config.gitRepo} refs/heads/${env.GIT_PUSH_BRANCH ?: config.gitBranch}; then
                                git rebase -X theirs FETCH_HEAD
                            fi
                            git push https://\${GIT_USER}:\${GIT_TOKEN}@${config.gitRepo} HEAD:refs/heads/${env.GIT_PUSH_BRANCH ?: config.gitBranch}
                        """
                    }
                }
            }
        }
    }
}
