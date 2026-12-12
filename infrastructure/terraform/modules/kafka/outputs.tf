output "kafka_broker_endpoint" {
  description = "Private Kafka bootstrap address."
  value       = "${aws_instance.broker.private_ip}:9092"
}
