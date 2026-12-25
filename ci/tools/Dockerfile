# The tools of the pipeline in one image. Jenkins runs its stages in it and make does the same on a laptop, so nobody
# has to install them, and both have the same versions. Everything is pinned: by the version of an image, or by the
# checksum that the release of the tool states, which is why there is a stage for each kind of processor.

FROM docker:29-cli AS downloads-amd64
ADD --checksum=sha256:22be11cadc25cd02401e94c0ccc91aa63467debb8485c2a755d98f4c0a9d1e2e \
    https://github.com/terraform-linters/tflint/releases/download/v0.66.0/tflint_linux_amd64.zip /downloads/tflint.zip
ADD --checksum=sha256:cdd433fdbc0929e7b9f9709dd9e72237fdfe1fc235674445c284b1e4b94a5c26 \
    https://github.com/terraform-linters/tflint-ruleset-aws/releases/download/v0.50.0/tflint-ruleset-aws_linux_amd64.zip \
    /downloads/rules.zip
ADD --checksum=sha256:b1c22172dd303f3be49e935aa56aa48a8b7a46e0bc838b4997d3bb451495870f --chmod=755 \
    https://github.com/jqlang/jq/releases/download/jq-1.8.2/jq-linux-amd64 /downloads/jq

FROM docker:29-cli AS downloads-arm64
ADD --checksum=sha256:1105a0a5ddee7cdac7957a3475571a946b839192ea1bc0c722c6c4686001067e \
    https://github.com/terraform-linters/tflint/releases/download/v0.66.0/tflint_linux_arm64.zip /downloads/tflint.zip
ADD --checksum=sha256:9be425f8a8e32b118b03a6f368d381aa8b9bebece5e4f9bb7d028e96ca9e0ee2 \
    https://github.com/terraform-linters/tflint-ruleset-aws/releases/download/v0.50.0/tflint-ruleset-aws_linux_arm64.zip \
    /downloads/rules.zip
ADD --checksum=sha256:8b85c817833814ddca00a144c33705546355afccf0cf39b188f3cdb48b852309 --chmod=755 \
    https://github.com/jqlang/jq/releases/download/jq-1.8.2/jq-linux-arm64 /downloads/jq

FROM downloads-${TARGETARCH} AS downloads
WORKDIR /downloads
RUN unzip -q tflint.zip && unzip -q rules.zip

FROM amazon/aws-cli:2.44.7
COPY --from=downloads /downloads/jq /downloads/tflint /usr/local/bin/docker /usr/local/bin/
# The version that infra/.tflint.hcl asks for.
COPY --from=downloads /downloads/tflint-ruleset-aws \
    /opt/tflint/github.com/terraform-linters/tflint-ruleset-aws/0.50.0/tflint-ruleset-aws
COPY --from=hashicorp/terraform:1.17.3 /bin/terraform /usr/local/bin/
COPY --from=aquasec/trivy:0.77.0 /usr/local/bin/trivy /usr/local/bin/
COPY --from=zricethezav/gitleaks:v8.30.1 /usr/bin/gitleaks /usr/local/bin/
COPY --from=prom/prometheus:v3.17.0 /bin/promtool /usr/local/bin/
COPY --from=prom/alertmanager:v0.35.1 /bin/amtool /usr/local/bin/
COPY --from=koalaman/shellcheck:v0.12.0 /bin/shellcheck /usr/local/bin/
COPY --from=hadolint/hadolint:v2.17.0 /bin/hadolint /usr/local/bin/
COPY --from=rhysd/actionlint:1.7.12 /usr/local/bin/actionlint /usr/local/bin/

# IN_TOOLS tells the scripts of ci/ that they have arrived.
ENV IN_TOOLS=1 TFLINT_PLUGIN_DIR=/opt/tflint TF_IN_AUTOMATION=1 CHECKPOINT_DISABLE=1 AWS_PAGER=
WORKDIR /work
ENTRYPOINT []
CMD ["bash"]
