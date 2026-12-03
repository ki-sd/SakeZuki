pipeline {
    agent { label 'sakezuki-release-agent' }

    options {
        disableConcurrentBuilds()
        skipDefaultCheckout()
        timestamps()
        timeout(time: 100, unit: 'MINUTES')
    }

    // Poll the dedicated main-only job. A pending GitHub run defers this same commit.
    triggers { pollSCM('H/5 * * * *') }

    stages {
        stage('Exact main revision and GitHub CI') {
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
                        for attempt in $(seq 1 70); do
                            if python3 deploy/blue-green/github_gate.py "$RELEASE_SHA"; then exit 0; fi
                            test "$(git ls-remote --exit-code origin refs/heads/main | cut -f1)" = "$RELEASE_SHA" || exit 1
                            test "$attempt" -eq 70 || sleep 30
                        done
                        exit 1
                    '''
                }
            }
        }
        stage('Check deployed revision') {
            steps {
                withCredentials([
                    sshUserPrivateKey(credentialsId: 'sakezuki-oci-deploy-key', keyFileVariable: 'OCI_KEY', usernameVariable: 'OCI_USER'),
                    file(credentialsId: 'sakezuki-oci-known-hosts', variable: 'OCI_KNOWN_HOSTS')
                ]) {
                    script {
                        env.DEPLOY_REQUIRED = sh(returnStdout: true, script: '''
                            set +x
                            set -eu
                            bash deploy/blue-green/ssh_release.sh sakezuki-status </dev/null > release-status.json
                            python3 -c 'import json, os; print(str(json.loads(open("release-status.json").read().splitlines()[-1])["active"]["sha"] != os.environ["RELEASE_SHA"]).lower())'
                            rm release-status.json
                        ''').trim()
                    }
                }
            }
        }
        stage('Build and push ARM64 images') {
            when { expression { env.DEPLOY_REQUIRED == 'true' } }
            steps {
                withCredentials([usernamePassword(credentialsId: 'sakezuki-ghcr-push',
                    usernameVariable: 'GHCR_USER', passwordVariable: 'GHCR_TOKEN')]) {
                    sh '''
                        set +x
                        bash deploy/blue-green/build_images.sh
                    '''
                }
                archiveArtifacts artifacts: 'sakezuki-release.json', fingerprint: true
            }
        }
        stage('Check main again and deploy through pinned SSH') {
            when { expression { env.DEPLOY_REQUIRED == 'true' } }
            steps {
                withCredentials([
                    string(credentialsId: 'sakezuki-github-verify', variable: 'GITHUB_VERIFY_TOKEN'),
                    sshUserPrivateKey(credentialsId: 'sakezuki-oci-deploy-key', keyFileVariable: 'OCI_KEY', usernameVariable: 'OCI_USER'),
                    file(credentialsId: 'sakezuki-oci-known-hosts', variable: 'OCI_KNOWN_HOSTS')
                ]) {
                    sh '''
                        set +x
                        set -eu
                        python3 deploy/blue-green/github_gate.py "$RELEASE_SHA"
                        bash deploy/blue-green/ssh_release.sh sakezuki-deploy < sakezuki-release.json
                    '''
                }
            }
        }
    }
}
