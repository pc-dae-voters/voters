# region, owner_email, eks_cluster_name, tf_state_bucket and ingress_private_zone_id are set from the EKS cluster's
# tf-config ConfigMap, and db_password from the voters app's tf-vars secret, see infra/aws/flux

variable "region" {
  description = "The AWS region."
  type        = string
}

variable "owner_email" {
  description = "Email address added to the resources' tags"
  type        = string
  default     = ""
}

variable "tf_state_bucket" {
  description = "S3 bucket holding the voters modules' state, read using terraform_remote_state"
  type        = string
}

variable "eks_cluster_name" {
  description = "EKS cluster the VPC is peered with, its pods can access the database"
  type        = string
}

variable "db_name" {
  description = "The name for the RDS database."
  type        = string
  default     = "voters"
}

variable "db_username" {
  description = "The master username for the RDS database, used by the voters app."
  type        = string
  default     = "voters"
}

variable "db_password" {
  description = "The master user's password, the voters app's VOTERS_PGPASSWORD. RDS doesn't allow /, @, \" or spaces"
  type        = string
  sensitive   = true
}

variable "ingress_domain" {
  description = "The EKS cluster's ingress domain, its cluster-config ConfigMap's dnsSuffix"
  type        = string
}

variable "ingress_private_zone_id" {
  description = "The EKS cluster's ingress domain's private hosted zone, the database's host name, voters-db.<domain>, is added to it"
  type        = string
}

variable "db_instance_class" {
  description = "The database's instance class, a db.t3.micro processes a simulated day of a million people too slowly"
  type        = string
  default     = "db.t3.medium"
}
