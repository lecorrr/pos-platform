// Checks every branch. What arrives on main is built, once, and goes to staging, where it has to prove itself: a chain
// of stores sells for some days, and a browser clicks through the back office. Then it is put into the account of
// production too. Nothing changes there until somebody deploys it, see ci/jenkins/deploy.Jenkinsfile.
//
// The work is done by scripts in ci/ that run on any machine, so a broken Jenkins keeps nobody from deploying.
pipeline {
    agent any

    options {
        timestamps()
        timeout(time: 90, unit: 'MINUTES')
        buildDiscarder(logRotator(numToKeepStr: '30'))
        // A second push waits for the first, because a deployment must not be cut off, nor meet another one.
        disableConcurrentBuilds()
    }

    stages {
        stage('Checks') {
            // All three to the end, even if one fails: who mends something wants to know everything at once.
            parallel {
                stage('Code') {
                    steps { sh 'ci/check.sh code' }
                    post { always { junit '**/build/test-results/test/*.xml' } }
                }
                stage('Page') {
                    steps { sh 'ci/check.sh page' }
                    post { always { junit 'backoffice/test-results/unit.xml' } }
                }
                stage('Configuration') {
                    steps { sh 'ci/check.sh configuration' }
                }
            }
        }

        stage('Release') {
            when { branch 'main' }
            stages {
                stage('Build') {
                    steps {
                        script {
                            env.RELEASE = sh(script: 'ci/release-name.sh', returnStdout: true).trim()
                            currentBuild.displayName = env.RELEASE
                        }
                        sh 'ci/build.sh "$RELEASE" "$POS_PLATFORM"'
                        sh 'ci/scan.sh "$RELEASE"'
                    }
                }
                stage('Staging') {
                    steps {
                        sh 'ci/publish.sh "$POS_STAGING" "$RELEASE"'
                        sh 'ci/deploy.sh "$POS_STAGING" "$RELEASE"'
                    }
                }
                stage('End-to-end test') {
                    steps { sh 'ci/e2e.sh "$POS_STAGING"' }
                    post {
                        always {
                            junit 'backoffice/test-results/e2e.xml'
                            // What the browser saw where a test has failed. Open it at https://trace.playwright.dev
                            archiveArtifacts artifacts: 'backoffice/test-results/**/trace.zip', allowEmptyArchive: true
                        }
                    }
                }
                stage('Ready for production') {
                    steps { sh 'ci/publish.sh "$POS_PRODUCTION" "$RELEASE"' }
                }
            }
        }
    }
}
