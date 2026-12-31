locals {
  kafka_enabled = var.kafka_ami_id != null

  default_service_definitions = {
    identity = {
      enabled           = true
      image_ready       = true
      start_stopped     = false
      routes_enabled    = true
      container_name    = "identity-service"
      port              = 8081
      cpu               = 512
      memory            = 1024
      desired_count     = var.ecs_desired_count
      image_tag         = var.identity_image_tag
      path_prefix       = "/api/v1/identity"
      priority          = 10
      health_check_path = "/actuator/health"
      environment       = {}
      secrets           = {}
    }
    organization = {
      enabled           = true
      image_ready       = true
      start_stopped     = false
      routes_enabled    = true
      container_name    = "organization-service"
      port              = 8082
      cpu               = 512
      memory            = 1024
      desired_count     = var.ecs_desired_count
      image_tag         = var.organization_image_tag
      path_prefix       = "/api/v1/organizations"
      priority          = 20
      health_check_path = "/actuator/health"
      environment       = {}
      secrets           = {}
    }
  }

  service_override_values = {
    for name, config in var.service_overrides : name => {
      for attribute, value in config : attribute => value if value != null
    }
  }

  service_definitions = merge(
    {
      for name, defaults in local.default_service_definitions : name => merge(
        defaults,
        lookup(local.service_override_values, name, {}),
        {
          environment = merge(defaults.environment, try(var.service_overrides[name].environment, {}))
          secrets     = merge(defaults.secrets, try(var.service_overrides[name].secrets, {}))
        }
      )
    },
    {
      for name, config in local.service_override_values : name => merge({
        enabled           = true
        image_ready       = false
        start_stopped     = true
        routes_enabled    = false
        container_name    = "${name}-service"
        port              = 8080
        cpu               = 512
        memory            = 1024
        desired_count     = var.ecs_desired_count
        image_tag         = "pending"
        path_prefix       = "/api/v1/${name}"
        priority          = 100
        health_check_path = "/actuator/health"
        environment       = {}
        secrets           = {}
      }, config) if !contains(keys(local.default_service_definitions), name)
    }
  )

  default_database_configs = {
    identity = {
      database_name           = "identity_db"
      master_username         = "identity_admin"
      instance_class          = var.db_instance_class
      allocated_storage       = var.db_allocated_storage
      max_allocated_storage   = var.db_max_allocated_storage
      backup_retention_period = var.backup_retention_period
      multi_az                = var.multi_az
    }
    organization = {
      database_name           = "organization_db"
      master_username         = "organization_admin"
      instance_class          = var.db_instance_class
      allocated_storage       = var.db_allocated_storage
      max_allocated_storage   = var.db_max_allocated_storage
      backup_retention_period = var.backup_retention_period
      multi_az                = var.multi_az
    }
  }

  additional_database_override_values = {
    for name, config in var.additional_database_configs : name => {
      for attribute, value in config : attribute => value if value != null
    }
  }

  database_configs = merge(
    local.default_database_configs,
    {
      for name, config in local.additional_database_override_values : name => merge({
        instance_class          = var.db_instance_class
        allocated_storage       = var.db_allocated_storage
        max_allocated_storage   = var.db_max_allocated_storage
        backup_retention_period = var.backup_retention_period
        multi_az                = var.multi_az
      }, config)
    }
  )

  database_passwords = merge({
    identity     = var.identity_db_password
    organization = var.organization_db_password
  }, var.additional_database_passwords)

  service_runtime_configs = {
    for name, service in local.service_definitions : name => merge(service, {
      environment = merge(
        name == "identity" ? {
          SPRING_DATASOURCE_URL      = "jdbc:postgresql://${module.databases[name].endpoint}:${module.databases[name].port}/${local.database_configs[name].database_name}"
          SPRING_DATASOURCE_USERNAME = local.database_configs[name].master_username
          CORS_ALLOWED_ORIGINS       = join(",", local.web_cors_origins)
          } : name == "organization" ? {
          SPRING_DATASOURCE_URL      = "jdbc:postgresql://${module.databases[name].endpoint}:${module.databases[name].port}/${local.database_configs[name].database_name}"
          SPRING_DATASOURCE_USERNAME = local.database_configs[name].master_username
          CORS_ALLOWED_ORIGINS       = join(",", local.web_cors_origins)
          } : {
          SERVER_PORT           = tostring(service.port)
          SPRING_DATASOURCE_URL = "jdbc:postgresql://${module.databases[name].endpoint}:${module.databases[name].port}/${local.database_configs[name].database_name}"
          CORS_ALLOWED_ORIGINS  = join(",", local.web_cors_origins)
        },
        contains(["device", "publication"], name) ? {
          "${upper(name)}_IDENTITY_BASE_URL"     = module.api_gateway.api_endpoint
          "${upper(name)}_ORGANIZATION_BASE_URL" = module.api_gateway.api_endpoint
        } : {},
        name == "publication" ? {
          PUBLICATION_DEVICE_BASE_URL   = module.api_gateway.api_endpoint
          PUBLICATION_MESSAGING_ENABLED = tostring(local.kafka_enabled)
        } : {},
        var.enable_organization_oidc && name == "device" ? {
          DEVICE_OIDC_ENABLED    = "true"
          DEVICE_OIDC_ISSUER     = local.keycloak_issuer
          DEVICE_OIDC_PUBLIC_KEY = var.identity_oidc_public_key
          DEVICE_OIDC_AUDIENCE   = var.oidc_audience
        } : {},
        var.enable_organization_oidc && name == "publication" ? {
          PUBLICATION_JWT_OIDC_ENABLED = "true"
          PUBLICATION_JWT_ISSUER       = local.keycloak_issuer
          PUBLICATION_JWT_PUBLIC_KEY   = var.identity_oidc_public_key
          PUBLICATION_JWT_AUDIENCE     = var.oidc_audience
        } : {},
        name == "device" ? { DEVICE_OUTBOX_ENABLED = tostring(local.kafka_enabled) } : {},
        local.kafka_enabled && contains(["device", "publication"], name) ? {
          KAFKA_BOOTSTRAP_SERVERS = module.kafka[0].kafka_broker_endpoint
        } : {},
        service.environment
      )
      secrets = merge(
        name == "identity" ? {
          SPRING_DATASOURCE_PASSWORD = "${module.databases[name].secret_arn}:password::"
          JWT_SECRET                 = aws_secretsmanager_secret_version.jwt.secret_arn
          } : name == "organization" ? {
          SPRING_DATASOURCE_PASSWORD = "${module.databases[name].secret_arn}:password::"
          JWT_SECRET                 = aws_secretsmanager_secret_version.jwt.secret_arn
          } : {
          JWT_SECRET                 = aws_secretsmanager_secret_version.jwt.secret_arn
          SPRING_DATASOURCE_USERNAME = "${aws_secretsmanager_secret.database_application[name].arn}:username::"
          SPRING_DATASOURCE_PASSWORD = "${aws_secretsmanager_secret.database_application[name].arn}:password::"
        },
        service.secrets
      )
    })
  }
}
