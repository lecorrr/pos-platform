variable "name" {
  type = string
}

variable "files" {
  type        = string
  description = "The directory monitoring/ of the repository"
}

variable "bucket" {
  type = object({
    name = string
    arn  = string
  })
  description = "Where the instance gets its files from"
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

variable "subnet_id" {
  type = string
}

variable "api_security_group_id" {
  type = string
}

variable "topic_arn" {
  type        = string
  description = "Who is told"
}
