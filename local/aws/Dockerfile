# The emulator of AWS, and the driver it wants for giving a PostgreSQL database a new password. Its own image comes
# without, and then only says so in its log.

FROM ministackorg/ministack:1.6.4 AS driver-amd64
ADD --checksum=sha256:feb7b1856f6ca805cc0e08739858f6cdfed8ce903390126af30343c62899a389 \
    https://files.pythonhosted.org/packages/b3/5d/42a8935ab280e8dcd7c07a655c0c3d25d62e9e242be1961ac14630f1294a/psycopg2_binary-2.9.13-cp313-cp313-musllinux_1_2_x86_64.whl \
    /tmp/driver.whl

FROM ministackorg/ministack:1.6.4 AS driver-arm64
ADD --checksum=sha256:3f699a5225094a5c61402984e2fc1eca20e940223e76767c88189efb0c313f69 \
    https://files.pythonhosted.org/packages/42/08/3091347b9fc5766e979aba6b0756ad14ce867a6bb245f3d69ac71fb768c6/psycopg2_binary-2.9.13-cp313-cp313-musllinux_1_2_aarch64.whl \
    /tmp/driver.whl

FROM driver-${TARGETARCH}
RUN python -m zipfile -e /tmp/driver.whl "$(python -c 'import site; print(site.getsitepackages()[0])')" \
    && python -c 'import psycopg2'
