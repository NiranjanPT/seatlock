// SeatLock CI: build, test, analyse, scan and publish. The steps live in the shared library seatlock-lib
// (github.com/NiranjanPT/seatlock-jenkins-lib); this file only says what runs when. Jenkins setup: devtools/,
// first-time steps: scripts/ci-bootstrap.md.
//
// One executor holds the whole build (agent any). Parallel branches are threads of it on the same node and
// workspace; every step runs its tool in its own pinned container (docker.image().inside), so nothing here
// waits for a second executor. Phases: [unit tests || frontend] -> ITs (alone) -> [SonarQube || Dependency-Check].
//
// Branches: main publishes Maven snapshots and pushes images (:<sha>, :main-latest); a tag vX.Y.Z (built by hand)
// publishes the release; any other branch builds, tests, analyses and scans, but publishes nothing.
// Trigger: the multibranch job scans GitHub every 2 minutes (GitHub cannot reach this laptop: no webhook).
// The library is pinned to a release tag, so a library change never reaches main unannounced: to upgrade, tag the
// library (vX.Y.Z, its own job tests it) and bump the tag here in a commit; this build then proves the new version.
@Library('seatlock-lib@v1.0.0') _

pipeline {
    agent any

    options {
        timestamps()
        timeout(time: 75, unit: 'MINUTES')
        buildDiscarder(logRotator(numToKeepStr: '15', artifactNumToKeepStr: '5'))
        disableConcurrentBuilds()
    }

    environment {
        CI = 'true'
    }

    stages {
        stage('Checkout & version') {
            steps {
                ciVersion()
                ciPrepare()
            }
        }

        stage('Build & unit tests') {
            parallel {
                stage('Backend unit tests') {
                    steps { mavenBuild() }
                }
                stage('Frontend') {
                    steps { frontendBuild() }
                }
            }
        }

        stage('Backend integration tests') {
            steps { mavenIntegrationTests() }
        }

        stage('Analysis') {
            parallel {
                stage('SonarQube') {
                    stages {
                        stage('Sonar backend') {
                            steps {
                                sonarAnalysis('backend')
                                qualityGate('backend')
                            }
                        }
                        stage('Sonar frontend') {
                            steps {
                                sonarAnalysis('frontend')
                                qualityGate('frontend')
                            }
                        }
                    }
                }
                stage('OWASP Dependency-Check') {
                    steps { owaspScan() }
                }
            }
        }

        stage('Publish Maven') {
            when { expression { env.CI_PUBLISH == 'true' } }
            steps { publishMaven() }
        }

        stage('Docker build') {
            steps { dockerBuildAll() }
        }

        stage('Trivy') {
            steps { trivyScan() }
        }

        stage('Push images') {
            when { expression { env.CI_PUBLISH == 'true' } }
            steps { dockerPush() }
        }
    }

    post {
        always {
            ciReports()
            buildSummary()
            notifySlack()
        }
        cleanup {
            dockerCleanup()
            cleanWs()
        }
    }
}
