"""Synthetic AWS CLI responses only. No credentials or subprocesses required."""
from contextlib import redirect_stdout
from io import StringIO
import json
from subprocess import CompletedProcess
import unittest
from unittest.mock import Mock

from qa_inventory import check_tags


REGION = "us-east-1"
ACCOUNT = "123456789012"
BASE = f"arn:aws:ec2:{REGION}:{ACCOUNT}:"
INSTANCE = BASE + "instance/i-0123456789abcdef0"
LINK = f"arn:aws:apigateway:{REGION}::/vpclinks/abc123"
CLUSTER = f"arn:aws:ecs:{REGION}:{ACCOUNT}:cluster/example"


def success(data):
    return CompletedProcess([], 0, json.dumps(data).encode(), b"")


def error(code, operation="DescribeInstances", message="private detail"):
    return CompletedProcess([], 254, b"", (
        f"An error occurred ({code}) when calling the {operation} operation: {message}\n").encode())


def tags(*arns):
    return {"ResourceTagMappingList": [{"ResourceARN": arn} for arn in arns]}


class Inventory(unittest.TestCase):
    def setUp(self):
        self.log = StringIO()
        capture = redirect_stdout(self.log)
        capture.__enter__()
        self.addCleanup(capture.__exit__, None, None, None)

    def test_exact_lookups(self):
        cases = [
            ("security-group-rule/sgr", "DescribeSecurityGroupRules", "--security-group-rule-ids",
             "SecurityGroupRules", "InvalidSecurityGroupRuleId.NotFound"),
            ("vpc-endpoint/vpce", "DescribeVpcEndpoints", "--vpc-endpoint-ids",
             "VpcEndpoints", "InvalidVpcEndpointId.NotFound"),
            ("instance/i", "DescribeInstances", "--instance-ids", "Reservations", "InvalidInstanceID.NotFound"),
            ("vpc/vpc", "DescribeVpcs", "--vpc-ids", "Vpcs", "InvalidVpcID.NotFound"),
            ("subnet/subnet", "DescribeSubnets", "--subnet-ids", "Subnets", "InvalidSubnetID.NotFound"),
            ("security-group/sg", "DescribeSecurityGroups", "--group-ids", "SecurityGroups", "InvalidGroup.NotFound"),
            ("route-table/rtb", "DescribeRouteTables", "--route-table-ids", "RouteTables", "InvalidRouteTableID.NotFound"),
        ]
        for path, operation, selector, field, code in cases:
            arn = BASE + path + "-0123456789abcdef0"
            with self.subTest(path=path):
                for result in (error(code, operation), success({field: []})):
                    run = Mock(return_value=result)
                    check_tags(tags(arn), REGION, ACCOUNT, run)
                    args = run.call_args.args
                    self.assertEqual(args[0], "ec2")
                    self.assertEqual(args[2:], (selector, arn.split("/")[-1], "--region", REGION))
                with self.assertRaises(SystemExit):
                    check_tags(tags(arn), REGION, ACCOUNT,
                               Mock(return_value=success({field: [{"State": "deleting"}]})))

    def test_link_requires_service_not_found(self):
        run = Mock(return_value=error("NotFoundException", "GetVpcLink"))
        check_tags(tags(LINK), REGION, ACCOUNT, run)
        run.assert_called_once_with("apigatewayv2", "get-vpc-link", "--vpc-link-id", "abc123", "--region", REGION)
        for data in ({}, {"VpcLinkStatus": "DELETING"}, {"VpcLinkStatus": "AVAILABLE"}):
            with self.assertRaises(SystemExit):
                check_tags(tags(LINK), REGION, ACCOUNT, Mock(return_value=success(data)))

    def test_invalid_or_unsupported_arns_never_queried(self):
        run = Mock()
        for arn in (None, 12, INSTANCE.replace("aws:", "aws-cn:"), INSTANCE.replace("ec2:", "rds:"),
                    INSTANCE.replace(REGION, "us-west-2"), INSTANCE.replace(ACCOUNT, "999999999999"),
                    INSTANCE.replace("/i-", "/sg-"), INSTANCE + "/extra", INSTANCE[:-1],
                    BASE + "volume/vol-01234567", LINK.replace("::", ":" + ACCOUNT + ":"),
                    LINK + "?a", CLUSTER + "\n", CLUSTER.replace(ACCOUNT, "000000000000")):
            with self.subTest(arn=arn), self.assertRaises(SystemExit):
                check_tags(tags(arn), REGION, ACCOUNT, run)
        run.assert_not_called()

    def test_failures_are_not_absence(self):
        for code in ("AccessDenied", "UnauthorizedOperation", "ExpiredToken", "Throttling",
                     "InvalidVpcID.NotFound", "InternalError", "NotFoundException"):
            with self.subTest(code=code), self.assertRaises(SystemExit):
                check_tags(tags(INSTANCE), REGION, ACCOUNT,
                           Mock(return_value=error(code, message="InvalidInstanceID.NotFound")))
        for result in (error("InvalidInstanceID.NotFound", "DescribeVpcs"),
                       CompletedProcess([], 255, b"", b"network failure"),
                       CompletedProcess([], 0, b"invalid", b""),
                       CompletedProcess([], 0, b'{"Reservations":[{}],"Reservations":[]}', b""),
                       success({}), success({"Reservations": None}), success({"Reservations": [{}]}),
                       success({"Reservations": [], "NextToken": "more"})):
            with self.assertRaises(SystemExit):
                check_tags(tags(INSTANCE), REGION, ACCOUNT, Mock(return_value=result))
        with self.assertRaises(SystemExit):
            check_tags(tags(INSTANCE), REGION, ACCOUNT, Mock(side_effect=OSError()))

    def test_ecs_requires_exact_inactive_cluster_and_integer_zeros(self):
        cluster = dict(clusterArn=CLUSTER, status="INACTIVE", activeServicesCount=0,
                       pendingTasksCount=0, runningTasksCount=0, registeredContainerInstancesCount=0)
        for changes in ({}, {"status": "ACTIVE"}, {"clusterArn": "other"}, {"runningTasksCount": False},
                        {"pendingTasksCount": 1}, {"activeServicesCount": None}, {"registeredContainerInstancesCount": 1}):
            run = Mock(return_value=success({"clusters": [{**cluster, **changes}], "failures": []}))
            if changes:
                with self.assertRaises(SystemExit):
                    check_tags(tags(CLUSTER), REGION, ACCOUNT, run)
            else:
                check_tags(tags(CLUSTER), REGION, ACCOUNT, run)
        with self.assertRaises(SystemExit):
            check_tags(tags(CLUSTER), REGION, ACCOUNT,
                       Mock(return_value=success({"clusters": [cluster], "failures": [{}]})))

    def test_mixed_inventory_reports_all_without_raw_values(self):
        run = Mock(side_effect=[success({"Reservations": []}), error("AccessDenied", "GetVpcLink")])
        with self.assertRaises(SystemExit):
            check_tags(tags(INSTANCE, "invalid\n::warning::", LINK), REGION, ACCOUNT, run)
        output = self.log.getvalue()
        self.assertIn("verified residual", output)
        self.assertEqual(output.count("BLOCKED"), 2)
        self.assertIn("AccessDenied", output)
        for private in (INSTANCE, LINK, "::warning::", "private detail"):
            self.assertNotIn(private, output)

    def test_incomplete_tag_inventory_blocks(self):
        for data in (None, {}, {"ResourceTagMappingList": {}}, {**tags(), "PaginationToken": "more"},
                     {**tags(), "NextToken": "more"}, {"ResourceTagMappingList": [{}]}):
            with self.subTest(data=data), self.assertRaises(SystemExit):
                check_tags(data, REGION, ACCOUNT, Mock())
