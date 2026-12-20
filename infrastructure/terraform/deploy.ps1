[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidateSet('qa', 'prod')]
    [string] $Environment,

    [Parameter(Mandatory)]
    [ValidatePattern('^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$')]
    [string] $StateBucket,

    [ValidateSet('Foundation', 'Release')]
    [string] $Stage = 'Release',

    [ValidatePattern('^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,95}$')]
    [string] $ReleaseId,

    [switch] $WithKeycloak,
    [ValidatePattern('^quay\.io/keycloak/keycloak@sha256:[a-f0-9]{64}$')]
    [string] $KeycloakSource,

    [string] $AwsRegion = 'us-east-1',
    [string] $StateRegion = 'us-east-1',
    [switch] $Apply
)

$ErrorActionPreference = 'Stop'
$env:AWS_PAGER = ''
$Environment = $Environment.ToLowerInvariant()
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$environmentDirectory = Join-Path $PSScriptRoot "environments/$Environment"
$stateKey = "$Environment/terraform.tfstate"

function Invoke-Checked {
    param([string] $Command, [string[]] $Arguments)

    & $Command @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "$Command failed (exit $LASTEXITCODE)."
    }
}

function Read-RemoteState {
    param([switch] $AllowEmpty)

    $raw = Invoke-Checked terraform @('state', 'pull')
    if ([string]::IsNullOrWhiteSpace(($raw -join "`n"))) {
        return $null
    }

    $state = ($raw -join "`n") | ConvertFrom-Json
    if (-not $state.lineage -or $null -eq $state.serial) {
        throw "The state at s3://$StateBucket/$stateKey is missing its lineage or serial."
    }
    $isEmpty = ($null -ne $state.resources -and $state.resources.Count -eq 0 -and
        $null -ne $state.outputs -and @($state.outputs.PSObject.Properties).Count -eq 0)
    if ($state.outputs.environment.value -ne $Environment -and -not ($AllowEmpty -and $isEmpty)) {
        throw "The state at s3://$StateBucket/$stateKey does not identify the expected environment."
    }
    return $state
}

function Get-Image {
    param([string] $Repository, [string] $Tag)

    $result = Invoke-Checked aws @(
        'ecr', 'batch-get-image', '--region', $AwsRegion, '--repository-name', $Repository,
        '--image-ids', "imageTag=$Tag", '--output', 'json'
    ) | ConvertFrom-Json
    if ($result.images.Count -eq 1 -and $result.images[0].imageId.imageDigest -match '^sha256:[a-f0-9]{64}$') {
        return $result.images[0].imageId.imageDigest
    }
    if ($result.failures.Count -eq 1 -and $result.failures[0].failureCode -eq 'ImageNotFound') {
        return $null
    }
    throw "Unexpected ECR result for $Repository and $Tag."
}

Push-Location $environmentDirectory
$planFile = [System.IO.Path]::GetTempFileName()
try {
    Invoke-Checked terraform @(
        'init', '-input=false', '-lockfile=readonly',
        "-backend-config=bucket=$StateBucket", "-backend-config=key=$stateKey",
        "-backend-config=region=$StateRegion", '-backend-config=encrypt=true',
        '-backend-config=use_lockfile=true'
    ) | Out-Host
    if ((Invoke-Checked terraform @('workspace', 'show')) -ne 'default') {
        throw 'Select the default Terraform workspace. The S3 key already separates QA and Prod.'
    }

    $allowEmptyState = $Stage -eq 'Foundation'
    $stateBefore = Read-RemoteState -AllowEmpty:$allowEmptyState
    $planArguments = @('plan', '-input=false', '-lock-timeout=60s', "-out=$planFile")
    if ($Stage -eq 'Foundation') {
        if ($stateBefore -and ($stateBefore.resources | Where-Object {
            $_.mode -eq 'managed' -and $_.type -in @('aws_ecs_cluster', 'aws_ecs_service')
        })) {
            throw 'The remote state already manages ECS. Use the Release stage.'
        }
        $planArguments += '-var=deploy_ecs=false'
    } else {
        if (-not $ReleaseId -or -not $stateBefore) {
            throw 'Run Foundation first for a new environment and supply a ReleaseId for Release.'
        }
        $tag = "$Environment-$ReleaseId"
        $identityUri = $stateBefore.outputs.identity_ecr_repository_url.value
        $organizationUri = $stateBefore.outputs.organization_ecr_repository_url.value
        $account = Invoke-Checked aws @('sts', 'get-caller-identity', '--query', 'Account', '--output', 'text')
        $registry = "$account.dkr.ecr.$AwsRegion.amazonaws.com"
        foreach ($uri in @($identityUri, $organizationUri)) {
            if (-not $uri -or -not $uri.StartsWith("$registry/")) {
                throw 'The remote state ECR repositories do not match the active AWS account and region.'
            }
        }
        $password = Invoke-Checked aws @('ecr', 'get-login-password', '--region', $AwsRegion)
        try {
            $password | & docker login --username AWS --password-stdin $registry
            if ($LASTEXITCODE -ne 0) { throw 'Docker login to ECR failed.' }
        } finally {
            Remove-Variable password
        }
        $images = @{
            'identity-service'     = $identityUri
            'organization-service' = $organizationUri
        }
        if ($stateBefore.outputs.keycloak_service_name.value -and -not $WithKeycloak) {
            throw 'The remote state already manages Keycloak. Include -WithKeycloak.'
        }
        if ($WithKeycloak) {
            $keycloakUri = $stateBefore.outputs.keycloak_ecr_repository_url.value
            if (-not $keycloakUri -or -not $keycloakUri.StartsWith("$registry/")) {
                throw 'The Keycloak repository is missing. Apply a release without Keycloak to provision it first.'
            }
            $images['keycloak'] = $keycloakUri
            $planArguments += "-var=keycloak_image_tag=$tag"
        }
        $expectedDigests = @{}
        foreach ($service in ($images.Keys | Sort-Object)) {
            $repository = $images[$service].Substring($registry.Length + 1)
            $image = "$($images[$service]):$tag"
            if (-not (Get-Image $repository $tag)) {
                $build = @('build', '--platform', 'linux/amd64', '--tag', $image)
                if ($service -eq 'keycloak') {
                    if (-not $KeycloakSource) {
                        throw 'Supply -KeycloakSource with the digest of the approved Keycloak image.'
                    }
                    $context = Join-Path $repo 'infrastructure/docker/keycloak'
                    $build += @('--build-arg', "KEYCLOAK_SOURCE=$KeycloakSource", $context)
                } else {
                    $build += @('--file', (Join-Path $repo "backend/$service/Dockerfile"), $repo)
                }
                Invoke-Checked docker $build | Out-Host
                Invoke-Checked docker @('push', $image) | Out-Host
            }
            $digest = Get-Image $repository $tag
            if (-not $digest) { throw "Image $image is missing in ECR." }
            $expectedDigests[$service] = $digest
            Write-Host "$image verified in ECR ($digest)"
        }
        $planArguments += @('-var=deploy_ecs=true', "-var=identity_image_tag=$tag", "-var=organization_image_tag=$tag")
    }

    $enableKeycloak = $WithKeycloak.IsPresent.ToString().ToLowerInvariant()
    $planArguments += @("-var=environment=$Environment", "-var=aws_region=$AwsRegion", "-var=enable_keycloak=$enableKeycloak")
    Invoke-Checked terraform $planArguments | Out-Host
    if ($Apply) {
        if ((Read-Host "Review the plan. Enter '$Environment' to apply it") -cne $Environment) {
            throw 'Apply cancelled.'
        }
        $currentState = Read-RemoteState -AllowEmpty:$allowEmptyState
        if ($stateBefore.lineage -ne $currentState.lineage -or $stateBefore.serial -ne $currentState.serial) {
            throw 'The remote state changed. Generate and review a new plan.'
        }
        Invoke-Checked terraform @('apply', '-input=false', '-lock-timeout=60s', $planFile) | Out-Host
        $stateAfter = Read-RemoteState
        if (-not $stateAfter) { throw 'The updated Terraform state is missing from S3.' }
        if ($Stage -eq 'Release') {
            $cluster = $stateAfter.outputs.ecs_cluster_name.value
            $serviceNames = @{
                'identity-service'     = $stateAfter.outputs.ecs_service_names.value.identity
                'organization-service' = $stateAfter.outputs.ecs_service_names.value.organization
            }
            if ($WithKeycloak) { $serviceNames['keycloak'] = $stateAfter.outputs.keycloak_service_name.value }
            $targetNames = @($serviceNames.Values)
            Invoke-Checked aws (@('ecs', 'wait', 'services-stable', '--region', $AwsRegion, '--cluster', $cluster, '--services') + $targetNames)

            $running = Invoke-Checked aws (@(
                'ecs', 'describe-services', '--region', $AwsRegion, '--cluster', $cluster, '--output', 'json', '--services'
            ) + $targetNames) | ConvertFrom-Json
            foreach ($service in $serviceNames.Keys) {
                $deployment = $running.services | Where-Object serviceName -eq $serviceNames[$service]
                if (-not $deployment -or $deployment.runningCount -lt 1) {
                    throw "No running tasks for $service."
                }
                $liveImage = Invoke-Checked aws @(
                    'ecs', 'describe-task-definition', '--region', $AwsRegion,
                    '--task-definition', $deployment.taskDefinition,
                    '--query', 'taskDefinition.containerDefinitions[0].image', '--output', 'text'
                )
                if ($liveImage -ne "$($images[$service])@$($expectedDigests[$service])") {
                    throw "$service stabilized with a different image. Check the ECS deployment events."
                }
                $targets = @($deployment.loadBalancers | Where-Object targetGroupArn)
                foreach ($target in $targets) {
                    Invoke-Checked aws @(
                        'elbv2', 'wait', 'target-in-service', '--region', $AwsRegion,
                        '--target-group-arn', $target.targetGroupArn
                    )
                }
                Write-Host "$service running with the verified release digest and healthy load balancer targets."
            }
            if ($Environment -eq 'qa') {
                $api = $stateAfter.outputs.api_base_url.value.TrimEnd('/')
                foreach ($check in @(
                    @{ Path = '/api/v1/identity/me'; Status = '401' },
                    @{ Path = '/api/v1/organizations?pageSize=1'; Status = '200' }
                )) {
                    $status = Invoke-Checked curl.exe @(
                        '--silent', '--show-error', '--max-time', '15', '--output', 'NUL',
                        '--write-out', '%{http_code}', "$api$($check.Path)"
                    )
                    if ($status -ne $check.Status) {
                        throw "GET $($check.Path) returned $status. Expected $($check.Status)."
                    }
                    Write-Host "GET $($check.Path) returned $status."
                }
                if ($WithKeycloak) {
                    $issuer = $stateAfter.outputs.keycloak_issuer.value
                    $metadata = Invoke-RestMethod "$issuer/.well-known/openid-configuration" -TimeoutSec 15
                    if ($metadata.issuer -cne $issuer) { throw 'Unexpected QA Keycloak issuer.' }
                }
                $verificationPlan = @($planArguments | Where-Object { $_ -notlike '-out=*' })
                & terraform @verificationPlan -detailed-exitcode
                if ($LASTEXITCODE -eq 2) { throw 'The repeat QA plan still proposes changes. Review the plan before retrying.' }
                if ($LASTEXITCODE -ne 0) { throw "The repeat QA plan failed (exit $LASTEXITCODE)." }
            }
        }
    }
} finally {
    Remove-Item -LiteralPath $planFile -ErrorAction SilentlyContinue
    Pop-Location
}
