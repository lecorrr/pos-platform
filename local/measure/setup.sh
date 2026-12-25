# shellcheck shell=bash
# Starts what is measured on, see compose.yaml: 3 GB of memory and 5 GB of disk. The first time it fills the database,
# which takes two minutes. "make down" throws everything away. local/reports.sh and local/load.sh read this file and
# then have
#
#   compose    the command for these containers
#   psql       the database, as its superuser
#   request    <path> [options of curl], the back office as the owner of the large merchant
#
# POS_API_IMAGE says what is measured, and POS_JAVA_OPTIONS starts it with other options for Java.

# Numbers with a point, wherever this runs. Where people write a comma, awk would read 2.5 as 2.
export LC_ALL=C.UTF-8

compose() { docker compose --file local/measure/compose.yaml --progress quiet "$@"; }
psql() { compose exec --no-TTY database psql --username postgres --dbname pos --quiet --set ON_ERROR_STOP=1 "$@"; }

compose up --detach --wait database aws
if [ -z "$(psql --tuples-only --no-align --command "SELECT to_regclass('measured_year')")" ]; then
  echo "Filling the database with a year of sales"
  psql --command "CREATE ROLE pos_app LOGIN"
  for migration in $(cd schema/src/main/resources/db/migration && printf '%s\n' V*.sql | sort --version-sort); do
    psql --single-transaction --file "/migration/$migration" > /dev/null
  done
  psql --file /fill.sql
fi

# What Terraform makes for the platform. The emulator asks nobody who they are here.
compose exec --no-TTY aws python - << 'PYTHON'
import boto3

aws = {"region_name": "us-east-1", "endpoint_url": "http://localhost:4566", "aws_access_key_id": "-", "aws_secret_access_key": "-"}
sqs, s3 = boto3.client("sqs", **aws), boto3.client("s3", **aws)
for name in ("receipts", "settlements"):
    queue = sqs.create_queue(QueueName=name)["QueueUrl"]
arn = sqs.get_queue_attributes(QueueUrl=queue, AttributeNames=["QueueArn"])["Attributes"]["QueueArn"]
s3.create_bucket(Bucket="settlements")
s3.put_bucket_notification_configuration(
    Bucket="settlements",
    NotificationConfiguration={"QueueConfigurations": [{"QueueArn": arn, "Events": ["s3:ObjectCreated:*"]}]},
)
PYTHON

compose up --detach api

office=http://localhost:8089/api/office/v1
cookies=$(mktemp)
trap 'rm -f "$cookies"' EXIT

request() {
  curl --silent --show-error --fail --cookie "$cookies" --cookie-jar "$cookies" --header 'Content-Type: application/json' \
    --header "X-XSRF-TOKEN: $(awk '$6 == "XSRF-TOKEN" { print $7 }' "$cookies")" "$office/$1" "${@:2}"
}

# The first answer is a refusal, and brings the cookie that every later request needs.
curl --silent --retry 60 --retry-delay 1 --retry-all-errors --cookie-jar "$cookies" --output /dev/null "$office/session"
password='{"password": "correct-horse-battery-staple"}'
invitation=invitations/$(printf 'm%.0s' {1..43})
! request "$invitation" > /dev/null 2>&1 || request "$invitation" --data "$password"
request session --data "{\"email\": \"ada@example.com\", ${password#\{}" > /dev/null
