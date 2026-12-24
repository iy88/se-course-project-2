pipeline {
    agent any

    tools {
        jdk 'jdk-27'
        maven 'maven-3.10.1'
        nodejs 'node-latest'
    }

    environment {
        PROJECT2_GITEA_SSH_URL = 'git@192.168.3.223:iy88/se-course-project-2.git'
        PROJECT2_DEPLOY_HOST = '192.168.3.221'
        PROJECT2_DEPLOY_USER = 'deploy'
    }

    options {
        skipDefaultCheckout()
        disableConcurrentBuilds()
        timeout(time: 45, unit: 'MINUTES')
        buildDiscarder(logRotator(numToKeepStr: '20'))
    }

    stages {
        stage('Checkout main') {
            steps {
                deleteDir()
                sshagent(credentials: ['project2-gitea-readonly']) {
                    sh '''
                        set -eu
                        export GIT_SSH_COMMAND='ssh -o BatchMode=yes -o StrictHostKeyChecking=yes'
                        git -c protocol.version=2 clone --depth=1 --single-branch --branch main \
                            --no-tags --filter=blob:none --no-checkout -- "$PROJECT2_GITEA_SSH_URL" source
                        cd source
                        git sparse-checkout set --cone backend frontend quality scripts/deploy
                        git checkout --detach refs/remotes/origin/main
                        test ! -e experiments
                        git show -s --format='Source SHA: %H'
                    '''
                }
            }
        }

        stage('Verify release orchestration') {
            steps {
                dir('source') {
                    sh '''
                        set -eu
                        python3 -B -m unittest discover -s scripts/deploy/tests -v
                        bash -n scripts/deploy/package-release.sh
                        bash -n scripts/deploy/upload-release.sh
                    '''
                }
            }
        }

        stage('Build backend and dual SPA') {
            parallel {
                stage('Backend') {
                    steps {
                        dir('source/backend') {
                            sh 'java -version && mvn -version && mvn -B -ntp --ignore-transitive-repositories -Dmaven.test.skip=true clean package'
                        }
                    }
                }

                stage('Dual SPA') {
                    steps {
                        dir('source/frontend') {
                            sh '''
                                set -eu
                                test "$(node --version)" = "v$(tr -d '[:space:]' < ../.node-version)"
                                test "pnpm@$(pnpm --version)" = "$(node -p 'require("./package.json").packageManager')"
                                pnpm install --frozen-lockfile --prefer-offline --registry=https://registry.npmmirror.com
                                pnpm run build
                            '''
                        }
                    }
                }
            }
        }

        stage('Package build') {
            steps {
                dir('source') {
                    sh 'bash scripts/deploy/package-release.sh'
                }
            }
        }

        stage('Deploy on ubuntu-pve') {
            steps {
                dir('source') {
                    timeout(time: 20, unit: 'MINUTES') {
                        sshagent(credentials: ['project2-deploy-ssh']) {
                            sh 'bash scripts/deploy/upload-release.sh'
                        }
                    }
                }
            }
        }
    }

    post {
        always {
            echo "Project2 pipeline result: ${currentBuild.currentResult}"
        }
        cleanup {
            deleteDir()
        }
    }
}
