variable "name" {
  type = string
}

variable "cidr" {
  type        = string
  default     = "10.0.0.0/16"
  description = "A /16, of which each subnet gets a /24"
}

variable "nat_gateways" {
  type        = number
  description = "2 survives the loss of a zone. 1 costs half and takes the way out from both zones when its zone fails"

  validation {
    condition     = contains([0, 1, 2], var.nat_gateways)
    error_message = "There are two zones, so 0, 1 or 2."
  }
}
