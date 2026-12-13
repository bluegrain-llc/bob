"""Write one Secret Manager payload to stdout on a GCE VM."""
import base64
import json
import sys
import urllib.request


def metadata(key):
    request = urllib.request.Request(
        f"http://169.254.169.254/computeMetadata/v1/{key}",
        headers={"Metadata-Flavor": "Google"},
    )
    with urllib.request.urlopen(request, timeout=10) as response:
        return response.read()


def main():
    secret = sys.argv[1]
    if secret not in {"garageaid-main-env", "garageaid-backoffice-env"}:
        raise ValueError("Unknown GarageAid environment")
    project = metadata("project/project-id").decode()
    token = json.loads(metadata("instance/service-accounts/default/token"))["access_token"]
    request = urllib.request.Request(
        f"https://secretmanager.googleapis.com/v1/projects/{project}/secrets/{secret}/versions/latest:access",
        headers={"Authorization": f"Bearer {token}"},
    )
    with urllib.request.urlopen(request, timeout=20) as response:
        payload = base64.b64decode(json.load(response)["payload"]["data"], validate=True)
    if not payload.strip():
        raise ValueError("Empty GarageAid environment")
    sys.stdout.buffer.write(payload)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError):
        sys.exit("Could not read the GarageAid environment from Secret Manager")
