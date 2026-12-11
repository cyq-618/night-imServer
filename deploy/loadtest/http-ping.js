// Gateway 公共 ping 压测：不依赖登录数据，用于验证入口限流、连接与基础延迟。
// 运行示例：
//   k6 run -e BASE_URL=http://127.0.0.1:8081 -e VUS=50 -e DURATION=60s deploy/loadtest/http-ping.js
import http from 'k6/http';
import { check, sleep } from 'k6';

export const options = {
  vus: Number(__ENV.VUS || 10),
  duration: __ENV.DURATION || '30s',
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(95)<300'],
  },
};

const BASE_URL = __ENV.BASE_URL || 'http://127.0.0.1:8081';

export default function () {
  const response = http.get(`${BASE_URL}/api/v1/ping`);
  check(response, {
    'ping status 200': (r) => r.status === 200,
  });
  sleep(Number(__ENV.SLEEP_SECONDS || 1));
}
