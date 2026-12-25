// Brings a release into an environment: the next one into production, or the one of before, when something is wrong
// with the current one. The pipeline has put both into the account, see the Jenkinsfile.
pipeline {
    agent none

    options {
        timestamps()
        buildDiscarder(logRotator(numToKeepStr: '100'))
        // The next one waits, and is planned when this one is through.
        disableConcurrentBuilds()
        skipDefaultCheckout()
    }

    stages {
        stage('Plan') {
            agent any
            steps {
                script { currentBuild.displayName = "${params.RELEASE} to ${params.ENVIRONMENT}" }
                checkOutTheRelease()
                sh 'ci/plan.sh "$ENVIRONMENT" "$RELEASE"'
            }
        }
        stage('Approval') {
            // Without an agent, so that Jenkins can do something else until somebody has read the plan.
            options { timeout(time: 2, unit: 'HOURS') }
            steps { input message: "Deploy ${params.RELEASE} to ${params.ENVIRONMENT}, as planned?", ok: 'Deploy' }
        }
        stage('Deploy') {
            agent any
            steps {
                checkOutTheRelease()
                // Exactly the plan from above. Terraform refuses if anything has changed since then.
                sh 'ci/deploy.sh "$ENVIRONMENT" "$RELEASE" --as-planned'
            }
        }
    }
}

// Infrastructure and scripts are part of a release, so they are those of its commit and not the newest ones.
def checkOutTheRelease() {
    checkout scm
    sh 'git checkout --quiet --detach "${RELEASE##*-}"'
}
