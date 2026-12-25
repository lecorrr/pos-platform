variable "name" {
  type = string
}

variable "host" {
  type        = string
  description = "Such as receipts.pos.example.com"
}

variable "certificate_arn" {
  type = string
}

variable "code" {
  type = object({
    bucket = string
    prefix = string
  })
  description = "Where the zip of this release is"
}

variable "architecture" {
  type = string
}

variable "permissions_boundary" {
  type = string
}

variable "receipt_days" {
  type        = number
  description = "How long customers find their receipts"
}

variable "https" {
  type        = bool
  description = "False only in the emulator"
}

variable "is_protected" {
  type = bool
}
