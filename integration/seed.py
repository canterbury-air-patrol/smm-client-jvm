"""Seed only the resources outside the JVM client's creation API."""
import os

from django.contrib.auth.models import User
from assets.models import Asset, AssetStatusValue, AssetType
from mission.models import MissionAssetStatusValue
from tokens.models import APIToken

user = User.objects.create_user("jvm-operator", "operator@example.com", os.environ["SMM_TEST_PASSWORD"])
kind = AssetType.objects.create(name="JVM Aircraft")
asset = Asset.objects.create(name="JVM Tracker", asset_type=kind, owner=user)
AssetStatusValue.objects.create(name="JVM Ready")
MissionAssetStatusValue.objects.create(name="JVM Searching")
raw, prefix, key = APIToken.generate()
APIToken.objects.create(
    key=key, prefix=prefix, owner=user, name="JVM device", scope_type="asset",
    asset=asset, can_read=True, can_write=True,
)
print(raw)
