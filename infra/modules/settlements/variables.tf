variable "name" {
  type = string
}

variable "office_address" {
  type        = string
  description = "The page that uploads"
}

variable "https" {
  type        = bool
  description = "False only in the emulator"
}

variable "is_protected" {
  type = bool
}
