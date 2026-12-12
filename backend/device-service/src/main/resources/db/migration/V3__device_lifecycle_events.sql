ALTER TABLE device_outbox DROP CONSTRAINT device_outbox_device_id_topic_key;
CREATE UNIQUE INDEX device_registration_once ON device_outbox(device_id)
    WHERE topic = 'device.registered.v1';
