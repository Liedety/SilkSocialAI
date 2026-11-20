"""Pairing payloads shared by the dashboard QR code, /api/status and /api/pair."""

APP_ID = "silksocial-hub"
PAIR_SCHEME = "silksocial"


def pair_url(ip: str, port: int) -> str:
    """OpenAI-compatible base URL the phone should use."""
    return f"http://{ip}:{int(port)}/v1"


def pair_payload(ip: str, port: int) -> str:
    """Text encoded into the dashboard QR code: silksocial://pair?url=http://<ip>:<port>/v1"""
    return f"{PAIR_SCHEME}://pair?url={pair_url(ip, port)}"
