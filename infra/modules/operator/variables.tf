variable "name" {
  type = string
}

variable "release" {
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

variable "vpc_id" {
  type = string
}

variable "subnet_ids" {
  type = list(string)
}

variable "database" {
  type = object({
    url               = string
    owner             = string
    port              = number
    security_group_id = string
    owner_secret_arn  = string
    app_secret_arn    = string
  })
}

variable "password_version" {
  type        = number
  description = "The function gives the application's role its password, so a new one has to run it"
}
