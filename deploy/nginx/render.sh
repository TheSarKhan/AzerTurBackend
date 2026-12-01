#!/usr/bin/env bash
# Prints the nginx config of one environment: nginx/render.sh test > /etc/nginx/sites-available/aztrip-test.conf
set -euo pipefail
cd "$(dirname "$0")"
case "${1:-}" in
  test) export API_HOST=testapi.aztrip.online MARKETPLACE_HOST=test.aztrip.online BUSINESS_HOST=testbusiness.aztrip.online ADMIN_HOST=testadmin.aztrip.online
        export API_PORT=8211 WEB_ROOT=/var/www/aztrip/test CERT_NAME=aztrip-test
        export ROBOTS='location = /robots.txt { default_type text/plain; return 200 "User-agent: *\nDisallow: /\n"; }' ;;
  prod) export API_HOST=api.aztrip.online MARKETPLACE_HOST=aztrip.online BUSINESS_HOST=business.aztrip.online ADMIN_HOST=admin.aztrip.online
        export API_PORT=8212 WEB_ROOT=/var/www/aztrip/prod CERT_NAME=aztrip-prod ROBOTS='' ;;
  *) echo "usage: $0 test|prod" >&2; exit 2 ;;
esac
envsubst '${API_HOST} ${MARKETPLACE_HOST} ${BUSINESS_HOST} ${ADMIN_HOST} ${API_PORT} ${WEB_ROOT} ${CERT_NAME} ${ROBOTS}' < aztrip.conf.tmpl
