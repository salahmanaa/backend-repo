pipeline {
    agent any

    environment {
        DOCKERHUB_USER = "${env.DOCKERHUB_USER ?: 'salahmanaa'}"
        IMAGE_NAME     = "${DOCKERHUB_USER}/backend"
    }

    parameters {
        booleanParam(name: 'PUSH_IMAGE', defaultValue: true, description: 'Pousser l’image vers Docker Hub')
        booleanParam(name: 'TRIGGER_DEPLOY', defaultValue: false, description: 'Déclencher le pipeline infra-deploy-repo après le push')
    }

    stages {
        stage('Checkout & Metadata') {
            steps {
                script {
                    def branch = (env.BRANCH_NAME ?: env.GIT_BRANCH ?: 'main')
                        .replaceFirst('^origin/', '')
                        .replaceAll('[^a-zA-Z0-9._-]', '-')
                    def commit = (env.GIT_COMMIT ?: sh(returnStdout: true, script: 'git rev-parse HEAD').trim())
                    env.SAFE_BRANCH = branch
                    env.IMAGE_TAG = "${branch}-${commit}"
                    echo "Building branch=${branch}, image=${IMAGE_NAME}:${env.IMAGE_TAG}"
                }
            }
        }

        stage('Build & Security Scan') {
            steps {
                dir('maven') {
                    echo "Building Maven project"
                    sh 'mvn -B clean verify'
                }
            }
        }

        stage('Build Docker Image') {
            steps {
                echo "Building Docker image ${IMAGE_NAME}:${IMAGE_TAG}"
                sh "docker build -t ${IMAGE_NAME}:${IMAGE_TAG} ."
            }
        }

        stage('Login Docker Hub') {
            when {
                expression { params.PUSH_IMAGE }
            }
            steps {
                withCredentials([usernamePassword(
                    credentialsId: 'dockerhub-creds',
                    usernameVariable: 'DOCKER_USER',
                    passwordVariable: 'DOCKER_PASS'
                )]) {
                    echo "Logging in to Docker Hub"
                    sh 'echo "$DOCKER_PASS" | docker login -u "$DOCKER_USER" --password-stdin'
                }
            }
        }

        stage('Push Docker Image') {
            when {
                expression { params.PUSH_IMAGE }
            }
            steps {
                script {
                    echo "Pushing Docker image ${IMAGE_NAME}:${IMAGE_TAG}"
                    sh "docker push ${IMAGE_NAME}:${IMAGE_TAG}"

                    // Tag latest uniquement pour main ou release
                    if (env.SAFE_BRANCH == 'main' || env.SAFE_BRANCH == 'release') {
                        sh "docker tag ${IMAGE_NAME}:${IMAGE_TAG} ${IMAGE_NAME}:latest"
                        sh "docker push ${IMAGE_NAME}:latest"
                    }
                }
            }
        }

        stage('Trigger Deployment') {
            when {
                allOf {
                    expression { params.PUSH_IMAGE && params.TRIGGER_DEPLOY }
                    expression { env.SAFE_BRANCH == 'main' || env.SAFE_BRANCH == 'release' }
                }
            }
            steps {
                catchError(buildResult: 'UNSTABLE', stageResult: 'FAILURE') {
                    build job: 'infra-deploy-repo', wait: false, parameters: [
                        string(name: 'DOCKERHUB_USER', value: "${DOCKERHUB_USER}"),
                        string(name: 'BACKEND_TAG', value: "${IMAGE_TAG}")
                    ]
                }
            }
        }
    }

    post {
        always {
            echo "Cleaning workspace..."
            deleteDir()
        }
        success {
            echo "Pipeline completed successfully!"
        }
        failure {
            echo "Pipeline failed!"
        }
    }
}
