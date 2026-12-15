"""Read-only checks for residual tagging references during a new QA bootstrap."""
import hashlib
import json
import re


# ARN kind -> ID prefix, CLI operation, exact selector, response list, service error.
EC2 = {
    "security-group-rule": ("sgr", "describe-security-group-rules", "--security-group-rule-ids",
                            "SecurityGroupRules", "InvalidSecurityGroupRuleId.NotFound"),
    "vpc-endpoint": ("vpce", "describe-vpc-endpoints", "--vpc-endpoint-ids",
                     "VpcEndpoints", "InvalidVpcEndpointId.NotFound"),
    "instance": ("i", "describe-instances", "--instance-ids",
                 "Reservations", "InvalidInstanceID.NotFound"),
    "vpc": ("vpc", "describe-vpcs", "--vpc-ids", "Vpcs", "InvalidVpcID.NotFound"),
    "subnet": ("subnet", "describe-subnets", "--subnet-ids", "Subnets", "InvalidSubnetID.NotFound"),
    "security-group": ("sg", "describe-security-groups", "--group-ids",
                       "SecurityGroups", "InvalidGroup.NotFound"),
    "route-table": ("rtb", "describe-route-tables", "--route-table-ids",
                    "RouteTables", "InvalidRouteTableID.NotFound"),
}


def cluster_matches(arn, region, account):
    return isinstance(arn, str) and re.fullmatch(
        rf"arn:aws:ecs:{re.escape(region)}:{re.escape(account)}:cluster/[A-Za-z0-9_-]{{1,255}}",
        arn) is not None


def empty_inactive(response, arn):
    if not isinstance(response, dict):
        return False
    clusters = response.get("clusters")
    if not isinstance(clusters, list) or response.get("failures") != [] or len(clusters) != 1:
        return False
    cluster = clusters[0]
    counters = ("activeServicesCount", "pendingTasksCount", "runningTasksCount",
                "registeredContainerInstancesCount")
    return (isinstance(cluster, dict) and cluster.get("clusterArn") == arn
            and cluster.get("status") == "INACTIVE"
            and all(type(cluster.get(counter)) is int and cluster[counter] == 0
                    for counter in counters))


def lookup(arn, region, account):
    if not isinstance(arn, str):
        return None
    if cluster_matches(arn, region, account):
        return "cluster", "ecs", "describe-clusters", "--clusters", arn, None, None
    # API Gateway control-plane ARNs have an empty account segment.
    link = re.fullmatch(rf"arn:aws:apigateway:{re.escape(region)}::/vpclinks/([a-z0-9]{{1,64}})", arn)
    if link:
        return ("vpc-link", "apigatewayv2", "get-vpc-link", "--vpc-link-id",
                link[1], None, "NotFoundException")
    match = re.fullmatch(
        rf"arn:aws:ec2:{re.escape(region)}:{re.escape(account)}:([a-z-]+)/([a-z]+)-(?:[0-9a-f]{{8}}|[0-9a-f]{{17}})",
        arn)
    if not match or match[1] not in EC2:
        return None
    prefix, action, selector, field, code = EC2[match[1]]
    if match[2] != prefix:
        return None
    return match[1], "ec2", action, selector, arn.split("/")[-1], field, code


def unique_fields(pairs):
    obj = dict(pairs)
    if len(obj) != len(pairs):
        raise ValueError("duplicate field")
    return obj


def verify(request, region, run):
    kind, service, action, selector, identifier, field, code = request
    result = run(service, action, selector, identifier, "--region", region)
    if result.returncode:
        # AWS CLI v2 uses 254 for service errors. Require a single matching diagnostic.
        operation = "".join(word.capitalize() for word in action.split("-"))
        error = re.fullmatch(
            rb"An error occurred \(([A-Za-z0-9.]+)\) when calling the ([A-Za-z0-9]+) operation: [^\r\n]+",
            result.stderr.strip())
        if result.returncode == 254 and not result.stdout.strip() and error and error[2] == operation.encode():
            if code and error[1] == code.encode():
                return True, code
            if error[1] in (b"AccessDenied", b"AccessDeniedException", b"UnauthorizedOperation",
                            b"ExpiredToken", b"ExpiredTokenException", b"Throttling", b"ThrottlingException"):
                return False, error[1].decode()
        return False, "AWS lookup failed"
    if result.stderr.strip():
        return False, "unexpected AWS diagnostic"
    response = json.loads(result.stdout, object_pairs_hook=unique_fields)
    if kind == "cluster":
        if isinstance(response, dict) and set(response) == {"clusters", "failures"} and empty_inactive(response, identifier):
            return True, "INACTIVE with four zero counters"
        return False, "cluster not verified inactive and empty"
    if field and response == {field: []}:
        return True, "empty exact lookup"
    return False, "resource present or response inconclusive"


def check_tags(tags, region, account, run):
    mappings = tags.get("ResourceTagMappingList") if isinstance(tags, dict) else None
    if (not isinstance(mappings, list) or set(tags) - {"ResourceTagMappingList", "PaginationToken"}
            or tags.get("PaginationToken") not in (None, "")):
        raise SystemExit("Incomplete QA tagging inventory. Reconcile privately.")
    blocked = False
    for index, mapping in enumerate(mappings, 1):
        arn = mapping.get("ResourceARN") if isinstance(mapping, dict) else None
        request = lookup(arn, region, account)
        digest = hashlib.sha256(str(arn).encode("utf-8", "replace")).hexdigest()[:12]
        kind = request[0] if request else "invalid/unsupported"
        ok, reason = False, "check ARN and resource type"
        if request:
            try:
                ok, reason = verify(request, region, run)
            except (ValueError, OSError):
                reason = "malformed response or CLI failure"
        status = "verified residual" if ok else "BLOCKED"
        print(f"QA tag #{index} {kind} sha256={digest}: {status} ({reason})")
        blocked |= not ok
    if blocked:
        raise SystemExit("Tagged infrastructure without state. Reconcile privately.")
