# Camunda RPA worker + a browser. The upstream image carries Robot Framework, rpaframework,
# SeleniumLibrary and Xvfb, but no browser; Selenium Manager fetches a matching chromedriver at
# run time, so only Chrome itself is added here.
FROM ghcr.io/camunda/rpa-worker:1.3.3
USER root
RUN apt-get update \
 && apt-get install -y --no-install-recommends wget ca-certificates \
 && wget -q -O /tmp/chrome.deb https://dl.google.com/linux/direct/google-chrome-stable_current_amd64.deb \
 && apt-get install -y --no-install-recommends /tmp/chrome.deb \
 && rm -rf /var/lib/apt/lists/* /tmp/chrome.deb
USER application
