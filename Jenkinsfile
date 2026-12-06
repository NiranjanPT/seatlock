// SeatLock CI: build, test, analyse, scan and publish. The steps live in the shared library seatlock-lib
// (github.com/NiranjanPT/seatlock-jenkins-lib); this file only says what runs when. Jenkins setup: devtools/,
// first-time steps: scripts/ci-bootstrap.md.
//
// Two top-level stages:
//   CI             holds the one executor (agent any) for everything that needs a machine. Parallel branches are
//                  threads of it on the same node and workspace; every step runs its tool in its own pinned container
//                  (docker.image().inside). Phases: [unit tests || frontend] -> ITs (alone) -> [SonarQube ||
//                  Dependency-Check] -> publish -> images -> Trivy -> push -> deploy dev (gitops bump, main only).
//                  Its post block reports and notifies Slack right away, before any human decision.
//   Prod approval  main only, with NO agent: a pending `input` holds no executor. Until P16 it only records the
//                  decision (there is no prod environment yet); then "approved" bumps values-aws.yaml.
//
// Branches: main publishes Maven snapshots, pushes images (:<sha>, :main-latest) and deploys them to dev by committing
// the tag to seatlock-gitops (ArgoCD rolls it out); a tag vX.Y.Z (built by hand) publishes the release; any other
// branch builds, tests, analyses and scans, but publishes and deploys nothing. renovate/* branches are built by hand.
// Trigger: the multibranch job scans GitHub every 2 minutes (GitHub cannot reach this laptop: no webhook).
// The library is pinned to a release tag, so a library change never reaches main unannounced: to upgrade, tag the
// library (vX.Y.Z, its own job tests it) and bump the tag here in a commit; this build then proves the new version.
@Library('seatlock-lib@v1.1.0') _

pipeline {
    // No agent for the pipeline as a whole: the CI stage takes the executor, the approval waits without one
    agent none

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
        stage('CI') {
            agent any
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

                stage('Deploy dev (gitops)') {
                    when { expression { env.CI_KIND == 'main' && env.CI_PUBLISH == 'true' } }
                    steps { gitopsBump() }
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

        stage('Prod approval') {
            agent none
            when { expression { env.CI_KIND == 'main' } }
            steps { prodApproval() }
        }
    }
}
