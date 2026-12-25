# The emulator on a laptop, see compose.yaml.

account     = "000000000000"
environment = "local"
host        = "pos.localhost"
zone        = "localhost"
alarm_email = "oncall@example.com"

# The emulator has the image of Amazon Linux for this one only.
architecture  = "x86_64"
instance_type = "t3.small"

capacity     = { min = 2, max = 2 }
database     = { instance_class = "db.t4g.micro", multi_az = false }
nat_gateways = 0
is_protected = false

# The simulator is a whole chain of stores behind one address, and its customers do not queue.
requests_per_address = 1000000

emulator = {
  # By name, because Docker gives them other addresses on every machine.
  api_containers = ["api-1", "api-2"]
  # The browser and the containers both find the emulator by this name.
  address = "http://aws.localhost:4566"
}
