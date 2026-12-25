# Jenkins for this repository, complete: its plugins, its settings and its jobs. Nobody clicks anything together, so a
# Jenkins that is lost is built again.
FROM jenkins/jenkins:2.580.3-lts-jdk21

USER root
# Docker, for the databases of the tests, the images and the containers in ci/compose.yaml.
COPY --from=docker:29-cli /usr/local/bin/docker /usr/local/bin/
COPY --from=docker:29-cli /usr/local/libexec/docker/cli-plugins /usr/local/libexec/docker/cli-plugins
# Node, for the back office.
COPY --from=node:22.24.0-trixie-slim /usr/local/bin/node /usr/local/bin/
COPY --from=node:22.24.0-trixie-slim /usr/local/lib/node_modules /usr/local/lib/node_modules
RUN ln -s ../lib/node_modules/npm/bin/npm-cli.js /usr/local/bin/npm \
    && ln -s ../lib/node_modules/npm/bin/npx-cli.js /usr/local/bin/npx \
    # On a laptop the repository is a folder that belongs to somebody else.
    && git config --system --add safe.directory '*'
# jenkins
USER 1000:1000

COPY plugins.txt /usr/share/jenkins/ref/
# Exactly these, and of what they need themselves the oldest version that will do. So a rebuild gives the same Jenkins.
RUN jenkins-plugin-cli --plugin-file /usr/share/jenkins/ref/plugins.txt --latest false

COPY jenkins.yaml /usr/share/jenkins/
ENV CASC_JENKINS_CONFIG=/usr/share/jenkins/jenkins.yaml
# There is nothing to set up with the wizard.
ENV JAVA_OPTS="-Djenkins.install.runSetupWizard=false -Dhudson.plugins.git.GitSCM.ALLOW_LOCAL_CHECKOUT=true"
