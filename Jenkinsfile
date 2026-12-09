pipeline {
    agent { label 'project2-linux' }

    options {
        skipDefaultCheckout()
        disableConcurrentBuilds()
        timeout(time: 45, unit: 'MINUTES')
        buildDiscarder(logRotator(numToKeepStr: '20'))
    }

    parameters {
        choice(name: 'MODE', choices: ['validate', 'release'], description: 'Validate only, or release to this job’s provisioned target.')
        string(name: 'RELEASE_SHA', defaultValue: '', description: 'Release only: full current main SHA, with a successful Project2 CI push run.')
        choice(name: 'DB_MODE', choices: ['migrate', 'init'], description: 'Use init only for a new database; otherwise use migrate.')
    }

    stages {
        stage('Checkout main') {
            steps {
                deleteDir()
                sshagent(credentials: ['project2-scm-readonly']) {
                    sh '''
                        set -eu
                        : "${PROJECT2_SCM_URL:?Configure the read-only SSH checkout URL on the job}"
                        export GIT_SSH_COMMAND='ssh -o BatchMode=yes -o StrictHostKeyChecking=yes'
                        git -c protocol.version=2 clone --depth=1 --single-branch --branch main \
                            --no-tags --filter=blob:none --no-checkout -- "$PROJECT2_SCM_URL" source
                        cd source
                        git sparse-checkout set --cone backend frontend quality scripts/deploy scripts/dev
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

        stage('Build and verify') {
            parallel {
                stage('Backend') {
                    steps {
                        dir('source/backend') {
                            sh 'java -version && ./mvnw -B -ntp clean verify'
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
                                for check in lint format:check typecheck check:contracts test build; do
                                    pnpm run "$check"
                                done
                            '''
                        }
                    }
                }

                stage('Release tooling') {
                    steps {
                        dir('source') {
                            sh '''
                                set -eu
                                for script in scripts/deploy/*.sh; do bash -n "$script"; done
                                python3 -m unittest discover -s scripts/deploy/tests -v
                            '''
                        }
                    }
                }
            }
        }

        stage('Require GitHub Actions for release SHA') {
            when { expression { params.MODE == 'release' } }
            steps {
                withCredentials([string(credentialsId: 'project2-github-actions-read', variable: 'PROJECT2_GITHUB_TOKEN')]) {
                    dir('source') {
                        sh 'set +x; python3 scripts/deploy/check-ci.py "$RELEASE_SHA"'
                    }
                }
            }
        }

        stage('Package verified build') {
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
