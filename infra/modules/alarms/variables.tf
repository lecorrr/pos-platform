variable "name" {
  type = string
}

variable "topic_arns" {
  type        = list(string)
  description = "Who is told"
}

variable "host" {
  type        = string
  description = "Checked from outside, all the way to the database"
}

variable "https" {
  type        = bool
  description = "False only in the emulator, which nobody checks from outside"
}

variable "is_always_on" {
  type        = bool
  description = "False where everything stops at night"
}

variable "load_balancer" {
  type        = string
  description = "The end of its ARN, which is its name in CloudWatch"
}

variable "database" {
  type        = string
  description = "The identifier of the instance"
}

variable "queues" {
  type = map(object({
    name        = string
    failed_name = string
  }))
}
