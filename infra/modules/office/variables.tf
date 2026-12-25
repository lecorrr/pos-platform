variable "name" {
  type = string
}

variable "host" {
  type        = string
  description = "Such as pos.example.com"
}

variable "certificate_arn" {
  type = string
}

variable "load_balancer" {
  type = object({
    arn      = string
    dns_name = string
  })
}

variable "api_certificate_name" {
  type        = string
  description = "A name on the certificate of the load balancer"
}

variable "upload_address" {
  type        = string
  description = "Where the browser uploads settlement files"
}

variable "requests_per_address" {
  type        = number
  description = "In five minutes. An address that sends more is refused until it sends less"
}

variable "https" {
  type        = bool
  description = "False only in the emulator"
}
