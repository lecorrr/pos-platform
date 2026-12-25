# The host for customers.

resource "aws_cloudfront_origin_access_control" "this" {
  name                              = "${var.name}-receipts"
  origin_access_control_origin_type = "s3"
  signing_behavior                  = "always"
  signing_protocol                  = "sigv4"
}

data "aws_cloudfront_cache_policy" "optimized" {
  name = "Managed-CachingOptimized"
}

resource "aws_cloudfront_response_headers_policy" "this" {
  name    = "${var.name}-receipts"
  comment = "A receipt is text and nothing else: no script, no frame, no picture from elsewhere"

  security_headers_config {
    content_security_policy {
      content_security_policy = "default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'"
      override                = true
    }

    content_type_options {
      override = true
    }

    # The address of a receipt is all it takes to read it, so it goes to nobody else.
    referrer_policy {
      referrer_policy = "no-referrer"
      override        = true
    }

    dynamic "strict_transport_security" {
      for_each = var.https ? [1] : []

      content {
        access_control_max_age_sec = 31536000
        override                   = true
      }
    }
  }

  custom_headers_config {
    items {
      header   = "X-Robots-Tag"
      value    = "noindex"
      override = true
    }
  }
}

resource "aws_cloudfront_distribution" "this" {
  comment         = "${var.name}: receipts"
  enabled         = true
  is_ipv6_enabled = true
  http_version    = "http2and3"
  price_class     = "PriceClass_100"
  aliases         = [var.host]

  origin {
    origin_id                = "receipts"
    domain_name              = aws_s3_bucket.this.bucket_regional_domain_name
    origin_path              = "/receipts"
    origin_access_control_id = aws_cloudfront_origin_access_control.this.id
  }

  origin {
    origin_id                = "not-yet"
    domain_name              = aws_s3_bucket.this.bucket_regional_domain_name
    origin_access_control_id = aws_cloudfront_origin_access_control.this.id
  }

  default_cache_behavior {
    target_origin_id           = "receipts"
    viewer_protocol_policy     = var.https ? "redirect-to-https" : "allow-all"
    allowed_methods            = ["GET", "HEAD"]
    cached_methods             = ["GET", "HEAD"]
    compress                   = true
    cache_policy_id            = data.aws_cloudfront_cache_policy.optimized.id
    response_headers_policy_id = aws_cloudfront_response_headers_policy.this.id
  }

  # The customer is often faster than the till, which may be offline. S3 says "forbidden" for a page that is missing,
  # because CloudFront may not list the bucket.
  ordered_cache_behavior {
    path_pattern               = "/not-yet.html"
    target_origin_id           = "not-yet"
    viewer_protocol_policy     = var.https ? "redirect-to-https" : "allow-all"
    allowed_methods            = ["GET", "HEAD"]
    cached_methods             = ["GET", "HEAD"]
    compress                   = true
    cache_policy_id            = data.aws_cloudfront_cache_policy.optimized.id
    response_headers_policy_id = aws_cloudfront_response_headers_policy.this.id
  }

  custom_error_response {
    error_code            = 403
    response_code         = 404
    response_page_path    = "/${aws_s3_object.not_yet.key}"
    error_caching_min_ttl = 5
  }

  restrictions {
    geo_restriction {
      restriction_type = "none"
    }
  }

  viewer_certificate {
    acm_certificate_arn      = var.certificate_arn
    ssl_support_method       = "sni-only"
    minimum_protocol_version = "TLSv1.2_2021"
  }
}

resource "aws_s3_object" "not_yet" {
  bucket        = aws_s3_bucket.this.id
  key           = "not-yet.html"
  source        = "${path.module}/not-yet.html"
  etag          = filemd5("${path.module}/not-yet.html")
  content_type  = "text/html; charset=utf-8"
  cache_control = "no-store"
}

data "aws_iam_policy_document" "bucket" {
  statement {
    sid       = "CloudFrontReads"
    actions   = ["s3:GetObject"]
    resources = ["${aws_s3_bucket.this.arn}/*"]

    principals {
      type        = "Service"
      identifiers = ["cloudfront.amazonaws.com"]
    }

    condition {
      test     = "StringEquals"
      variable = "AWS:SourceArn"
      values   = [aws_cloudfront_distribution.this.arn]
    }
  }

  dynamic "statement" {
    for_each = var.https ? [1] : []

    content {
      sid       = "OnlyWithTls"
      effect    = "Deny"
      actions   = ["s3:*"]
      resources = [aws_s3_bucket.this.arn, "${aws_s3_bucket.this.arn}/*"]

      principals {
        type        = "*"
        identifiers = ["*"]
      }

      condition {
        test     = "Bool"
        variable = "aws:SecureTransport"
        values   = ["false"]
      }
    }
  }
}

resource "aws_s3_bucket_policy" "this" {
  bucket = aws_s3_bucket.this.id
  policy = data.aws_iam_policy_document.bucket.json
}
