"""Supertext SDK. Everything that talks to the API is versioned with it:

    from supertext import v1          # or: from supertext.v1 import SupertextClient
    from supertext import v2          # the platform API (api-platform.supertext.com)

    client = v1.SupertextClient(api_key)

 The HTTP layer every version shares is
:mod:`supertext.transport` (also re-exported from ``supertext.v1``).
"""

from . import v1, v2
from .version import SDK_VERSION

__version__ = SDK_VERSION

__all__ = ["SDK_VERSION", "__version__", "v1", "v2"]
