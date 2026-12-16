// SeatLock CI: build, test, analyse, scan and publish. The steps live in the shared library seatlock-lib
// (github.com/NiranjanPT/seatlock-jenkins-lib); this file only says what runs when. Jenkins setup: devtools/,
// first-time steps: scripts/ci-bootstrap.md.
//
// Two top-level stages:
//   CI             holds the one executor (agent any) for everything that needs a machine. Parallel branches are
//                  threads of it on the same node and workspace; every step runs its tool in its own pinned container
//                  (docker.image().inside). Phases: [unit tests || frontend] -> ITs (alone) -> [SonarQube ||
//                  Dependency-Check] -> publish -> images -> Trivy -> push (Nexus + ECR) -> deploy dev (gitops bump,
//                  main only). Changes under infra/ also get "Infra checks" (terraform fmt/validate, ansible syntax).
//                  Its post block reports and notifies Slack right away, before any human decision.
//   Prod approval  main only, with NO agent: a pending `input` holds no executor. "Approved" (P16) takes an executor
//                  only then, tags the images prod-<sha> in ECR and commits the sha to values-aws.yaml; ArgoCD on the
//                  k3s instance rolls it out (when it next runs, if it is stopped). Rejected or no answer: nothing.
//
// Branches: main publishes Maven snapshots, pushes images (:<sha>, :main-latest; Nexus and ECR) and deploys them to dev by committing
// the tag to seatlock-gitops (ArgoCD rolls it out); a tag vX.Y.Z (built by hand) publishes the release; any other
// branch builds, tests, analyses and scans, but publishes and deploys nothing. renovate/* branches are built by hand.
// Trigger: the multibranch job scans GitHub every 2 minutes (GitHub cannot reach this laptop: no webhook).
// The library is pinned to a release tag, so a library change never reaches main unannounced: to upgrade, tag the
// library (vX.Y.Z, its own job tests it) and bump the tag here in a commit; this build then proves the new version.
@Library('seatlock-lib@v1.2.2') _

pipeline {
    // No agent for the pipeline as a whole: the CI stage takes the executor, the approval waits without one
    agent none

    options {
        timestamps()
        // 150 min for the whole run, the 15-min approval wait included: the ECR push alone took 41 min for one image
        // over a phone hotspot (build #19); 75 min aborted it. A slow but healthy push must finish, a hung one still ends.
        timeout(time: 150, unit: 'MINUTES')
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
                        // infra/ (P16) without any AWS credentials: format and validate (no state, no plan: plans
                        // are reviewed by a human with `make aws-plan`), and the playbook's syntax
                        stage('Infra checks') {
                            when { changeset 'infra/**' }
                            steps {
                                script {
                                    String terraform = 'hashicorp/terraform:1.17.3@sha256:6d6999dfef9c3b8c2e2b34bd13cd8c5f856b17565933d505c62add4893891a0f'
                                    String python = 'python:3.14.10-slim-trixie@sha256:f57c4c23b985d95deea5bc5249e2f9c8a512b4cc9d5d3fd31900cbd2f5f0a604'
                                    // Cache volumes owned by the agent's uid (provider ~100 MB, pip wheels)
                                    sh "docker run --rm -u 0 --entrypoint sh -v seatlock-ci-terraform:/c ${terraform} -c 'chown 1000:1000 /c'"
                                    sh "docker run --rm -u 0 --entrypoint sh -v seatlock-ci-pip:/c ${python} -c 'chown 1000:1000 /c'"
                                    docker.image(terraform).inside('--entrypoint= -v seatlock-ci-terraform:/cache/terraform') {
                                        sh '''
                                            export TF_PLUGIN_CACHE_DIR=/cache/terraform TF_IN_AUTOMATION=1 HOME=/tmp
                                            terraform fmt -check -recursive -diff infra/terraform
                                            for s in shared prod secrets; do
                                                for i in 1 2 3; do
                                                    terraform -chdir=infra/terraform/stacks/$s init -backend=false -input=false -no-color >/dev/null && break
                                                    [ $i = 3 ] && exit 1; echo "terraform init $s failed (attempt $i), retrying"; sleep 20
                                                done
                                                terraform -chdir=infra/terraform/stacks/$s validate -no-color
                                            done
                                        '''
                                    }
                                    docker.image(python).inside('-v seatlock-ci-pip:/cache/pip') {
                                        sh '''
                                            export PIP_CACHE_DIR=/cache/pip HOME=/tmp
                                            python -m venv /tmp/ansible
                                            /tmp/ansible/bin/pip install --quiet --retries 5 --timeout 60 ansible-core==2.22.1
                                            /tmp/ansible/bin/ansible-galaxy collection install --timeout 60 -p /tmp/collections ansible.posix==2.2.2
                                            cd infra/ansible
                                            ANSIBLE_COLLECTIONS_PATH=/tmp/collections /tmp/ansible/bin/ansible-playbook -i 'seatlock-k3s,' --syntax-check site.yml
                                        '''
                                    }
                                }
                            }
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
                    steps {
                        // Nexus for dev (minikube), ECR for prod (k3s on EC2): the same images, the same tags
                        dockerPush()
                        dockerPush(registry: 'ecr')
                    }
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
