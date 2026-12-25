output "queue" {
  value = module.queue
}

output "distribution" {
  value = {
    domain_name    = aws_cloudfront_distribution.this.domain_name
    hosted_zone_id = aws_cloudfront_distribution.this.hosted_zone_id
  }
}
