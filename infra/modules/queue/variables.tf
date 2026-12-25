variable "name" {
  type = string
}

variable "visibility_timeout_seconds" {
  type        = number
  description = "Longer than the slowest handling of a message, or a second reader starts on it as well"
}
