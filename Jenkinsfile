pipeline {
    agent { label 'sakezuki-deploy-agent' }

    options {
        disableConcurrentBuilds()
        skipDefaultCheckout()
        timestamps()
        timeout(time: 70, unit: 'MINUTES')
        buildDiscarder(logRotator(numToKeepStr: '20'))
    }

    triggers { pollSCM('H/5 * * * *') }

    stages {
        stage('Exact main revision and published release') {
            steps {
                deleteDir()
                checkout scm
                script {
                    env.RELEASE_SHA = sh(script: 'git rev-parse HEAD', returnStdout: true).trim()
                }
                withCredentials([string(credentialsId: 'sakezuki-github-verify', variable: 'GITHUB_VERIFY_TOKEN')]) {
                    sh '''
                        set +x
                        set -eu
                        test "${SAKEZUKI_DEPLOY_ENABLED:-}" = true
                        for attempt in $(seq 1 100); do
                            test "$(git ls-remote --exit-code origin refs/heads/main | cut -f1)" = "$RELEASE_SHA"
                            if python3 deploy/blue-green/github_gate.py "$RELEASE_SHA" > release.tmp; then
                                mv release.tmp sakezuki-release.json
                                exit 0
                            fi
                            test "$attempt" -ne 100
                            sleep 30
                        done
                    '''
                }
                archiveArtifacts artifacts: 'sakezuki-release.json', fingerprint: true
            }
        }
        stage('Check main and deploy through pinned SSH') {
            steps {
                withCredentials([
                    string(credentialsId: 'sakezuki-github-verify', variable: 'GITHUB_VERIFY_TOKEN'),
                    sshUserPrivateKey(credentialsId: 'sakezuki-oci-deploy-key', keyFileVariable: 'OCI_KEY', usernameVariable: 'OCI_USER'),
                    file(credentialsId: 'sakezuki-oci-known-hosts', variable: 'OCI_KNOWN_HOSTS')
                ]) {
                    sh 'bash deploy/blue-green/deploy_verified.sh'
                }
            }
        }
    }
}
