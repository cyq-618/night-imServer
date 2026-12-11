// 设备会话同步压测：需要先登录拿到 access token 与 deviceId。
// 运行示例：
//   k6 run -e BASE_URL=http://127.0.0.1:8081 -e ACCESS_TOKEN=<token> -e VUS=20 deploy/loadtest/http-sync.js
import http from 'k6/http';
import { check, sleep } from 'k6';

const ACCESS_TOKEN = __ENV.ACCESS_TOKEN;
if (!ACCESS_TOKEN) {
  throw new Error('ACCESS_TOKEN is required: 先调用 /api/v1/auth/login 获取 access token');
}

export const options = {
  vus: Number(__ENV.VUS || 10),
  duration: __ENV.DURATION || '30s',
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(95)<800'],
  },
};

const BASE_URL = __ENV.BASE_URL || 'http://127.0.0.1:8081';

export default function () {
  const response = http.get(`${BASE_URL}/api/v1/sync/conversations`, {
    headers: { Authorization: `Bearer ${ACCESS_TOKEN}` },
  });
  check(response, {
    'sync status 200': (r) => r.status === 200,
  });
  sleep(Number(__ENV.SLEEP_SECONDS || 1));
}
