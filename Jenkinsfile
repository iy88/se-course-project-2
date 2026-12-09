pipeline {
    agent { label 'project2-linux' }

    options {
        skipDefaultCheckout()
        disableConcurrentBuilds()
        timeout(time: 45, unit: 'MINUTES')
        buildDiscarder(logRotator(numToKeepStr: '20'))
    }

    parameters {
        choice(name: 'MODE', choices: ['build', 'release'], description: 'Build only, or release to the provisioned Ubuntu origin.')
        string(name: 'RELEASE_SHA', defaultValue: '', description: 'Release only: full current Gitea main SHA.')
        choice(name: 'DB_MODE', choices: ['migrate', 'init'], description: 'Use init only for a new database; otherwise use migrate.')
    }

    stages {
        stage('Checkout main') {
            steps {
                deleteDir()
                sshagent(credentials: ['project2-gitea-readonly']) {
                    sh '''
                        set -eu
                        : "${PROJECT2_GITEA_SSH_URL:?Configure the read-only Gitea SSH URL on the job}"
                        export GIT_SSH_COMMAND='ssh -o BatchMode=yes -o StrictHostKeyChecking=yes'
                        git -c protocol.version=2 clone --depth=1 --single-branch --branch main \
                            --no-tags --filter=blob:none --no-checkout -- "$PROJECT2_GITEA_SSH_URL" source
                        cd source
                        git sparse-checkout set --cone backend frontend quality scripts/deploy
                        git checkout --detach refs/remotes/origin/main
                        test ! -e experiments
                        git show -s --format='Source SHA: %H'
                        if [ "$MODE" = release ]; then
                            test "$RELEASE_SHA" = "$(git rev-parse HEAD)"
                        fi
                    '''
                }
            }
        }

        stage('Build backend and dual SPA') {
            parallel {
                stage('Backend') {
                    steps {
                        dir('source/backend') {
                            sh 'java -version && ./mvnw -B -ntp -Dmaven.test.skip=true clean package'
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
                                pnpm install --frozen-lockfile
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

        stage('Release on target') {
            when { expression { params.MODE == 'release' } }
            steps {
                dir('source') {
                    sshagent(credentials: ['project2-deploy-ssh']) {
                        script {
                            if (params.DB_MODE == 'init') {
                                withCredentials([string(credentialsId: 'project2-postgres-init', variable: 'POSTGRES_INIT_ADMIN_PASSWORD')]) {
                                    sh 'set +x; bash scripts/deploy/upload-release.sh "$RELEASE_SHA" init'
                                }
                            } else {
                                sh 'bash scripts/deploy/upload-release.sh "$RELEASE_SHA" migrate'
                            }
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
