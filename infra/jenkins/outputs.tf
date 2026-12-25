output "instance" {
  description = "To open a session on, see docs/jenkins.md"
  value       = aws_instance.this.id
}
