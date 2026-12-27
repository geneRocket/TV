"""Route each requests hop independently, including script and dependency downloads."""
from urllib.parse import urlsplit

from requests.adapters import HTTPAdapter
from requests.exceptions import ConnectionError, Timeout
from requests.utils import select_proxy


def install():
    from com.github.catvod.net import OkHttp
    from com.github.catvod.net.interceptor import ProxyRequestInterceptor

    if not getattr(HTTPAdapter.send, "_tv_proxy", False):
        HTTPAdapter.send = wrap(HTTPAdapter.send, OkHttp.selector,
                                ProxyRequestInterceptor.shouldRetryWithProxy)


def wrap(send, current_selector, should_retry):
    def routed(adapter, request, stream=False, timeout=None, verify=True, cert=None, proxies=None):
        def execute(routes):
            return send(adapter, request, stream=stream, timeout=timeout, verify=verify,
                        cert=cert, proxies=routes)

        url = urlsplit(request.url)
        if not url.hostname or select_proxy(request.url, proxies) is not None:
            return execute(proxies)

        selector = current_selector()
        endpoint = selector.socksUrl(url.hostname)
        if not endpoint:
            return execute(proxies)

        # socks5h sends the destination hostname to SOCKS even if local DNS failed.
        # Never mutate the session's mapping: redirects may point to a local service.
        route = {url.scheme: "socks5h://" + str(endpoint).split("://", 1)[1]}
        if not selector.canLearn(url.hostname):
            return execute(route)
        if request.method not in ("GET", "HEAD") or request.body is not None:
            return execute(proxies)

        try:
            response = execute(proxies)
        except (ConnectionError, Timeout):
            pass
        else:
            if not should_retry(response.status_code):
                return response
            response.close()

        response = execute(route)
        if 200 <= response.status_code < 300:
            selector.learn(url.hostname)
        return response

    routed._tv_proxy = True
    return routed
