"""Archive without Apple credentials. Only export can provision and cloud sign."""
import os
from pathlib import Path
import plistlib
import subprocess
import sys
import tempfile


def run(*args):
    subprocess.run(args, check=True)


def verify(product, source, team, version):
    info = plistlib.loads((product / "Info.plist").read_bytes())
    signed = plistlib.loads(subprocess.check_output(
        ["codesign", "--display", "--entitlements", "-", "--xml", product]))
    expected = plistlib.loads(source.read_bytes())
    expected["application-identifier"] = team + "." + info["CFBundleIdentifier"]
    expected["com.apple.developer.team-identifier"] = team
    for key, value in expected.items():
        if signed.get(key) != value:
            raise ValueError(f"{product.name} incorrect entitlement {key}")
    if info["CFBundleVersion"] != version or signed.get("get-task-allow"):
        raise ValueError(f"Invalid release signature or version on {product.name}")
    print(f"Verified {product.name} {version}", flush=True)


def export(team, version, output, work):
    archive = work / "Agent.xcarchive"
    key = Path(os.environ["ASC_KEY_PATH"]).resolve(strict=True)
    auth = (
        "-allowProvisioningUpdates",
        "-authenticationKeyPath", key,
        "-authenticationKeyID", os.environ["ASC_KEY_ID"],
        "-authenticationKeyIssuerID", os.environ["ASC_ISSUER_ID"],
    )
    run("xcodebuild", "-project", "Agent.xcodeproj", "-scheme", "Agent",
        "-configuration", "Release", "-destination", "generic/platform=iOS",
        "-archivePath", archive, "CODE_SIGNING_ALLOWED=NO",
        f"DEVELOPMENT_TEAM={team}", f"CURRENT_PROJECT_VERSION={version}", "archive")
    # Export reads entitlements from existing signatures. Seed them inside out
    # with ad hoc signatures, which need no Apple Development identity.
    app = Path("Agent.app")
    targets = {app / "PlugIns" / (src.stem + ".appex"): src
               for src in Path(".").glob("*/Agent*.entitlements") if src.parent.name != "App"}
    targets[app] = Path("App/Agent.entitlements")
    products = archive / "Products/Applications"
    if set((products / app / "PlugIns").glob("*.appex")) != {
            products / name for name in targets if name != app}:
        raise ValueError("Extension entitlements do not match archive")
    for name, src in targets.items():
        product = products / name
        info = plistlib.loads((product / "Info.plist").read_bytes())
        entitlements = plistlib.loads(src.read_bytes())
        entitlements["application-identifier"] = f"{team}.{info['CFBundleIdentifier']}"
        entitlements["com.apple.developer.team-identifier"] = team
        prepared = work / src.name
        prepared.write_bytes(plistlib.dumps(entitlements))
        run("codesign", "--force", "--sign", "-", "--entitlements", prepared, product)
    # Unsigned archives omit the team that Xcode associates with its API-key session.
    archive_info = archive / "Info.plist"
    metadata = plistlib.loads(archive_info.read_bytes())
    metadata["ApplicationProperties"]["Team"] = team
    archive_info.write_bytes(plistlib.dumps(metadata))
    options = work / "export.plist"
    options.write_bytes(plistlib.dumps(dict(method="app-store-connect", teamID=team,
        signingStyle="automatic", manageAppVersionAndBuildNumber=False)))
    run("xcodebuild", "-exportArchive", "-archivePath", archive,
        "-exportOptionsPlist", options, "-exportPath", output, *auth,
        f"DEVELOPMENT_TEAM={team}", "CODE_SIGN_STYLE=Automatic")
    run("ditto", "-x", "-k", output / "Agent.ipa", work / "unpacked")
    payload = work / "unpacked/Payload"
    run("codesign", "--verify", "--deep", "--strict", payload / app)
    for name, src in targets.items():
        verify(payload / name, src, team, version)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as temp:
        export(sys.argv[1], sys.argv[2], Path(sys.argv[3]), Path(temp))
