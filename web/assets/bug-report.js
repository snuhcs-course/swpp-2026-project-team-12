// 문제 신고: the same report the app sends to /api/reports/, without a screenshot.
import { icon } from './icons.js';

const e = value => String(value ?? '').replace(/[&<>"']/g, ch => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[ch]);
const clip = (value, limit) => String(value ?? '').slice(0, limit);

/** Short, controlled cause of the failure the tester just saw; never the raw message. */
export function failureCause(error) {
  if (!error) return '';
  if (error.unavailable) return error.status ? `server_${error.status}` : 'connection';
  return error.status ? `http_${error.status}` : 'client';
}

export function reportPayload(description, { screen = '', source = '', elder = false, error = null, browser = globalThis.navigator } = {}) {
  const text = String(description ?? '').trim();
  if (!text) throw Object.assign(new Error('어떤 문제가 있었는지 적어 주세요.'), { field: 'description' });
  if (text.length > 2000) throw Object.assign(new Error('신고 내용은 2,000자까지 적을 수 있어요.'), { field: 'description' });
  return {
    description: text,
    context: {
      screen: clip(screen, 40), source: clip(source, 40), app_version: 'web',
      device: clip(browser?.userAgent, 120), os_version: clip(browser?.userAgentData?.platform || browser?.platform, 40),
      elder_mode: Boolean(elder), failure_cause: failureCause(error),
    },
  };
}

export function reportFormMarkup(error = null) {
  return `<p class="help">어떤 문제가 있었는지 알려 주세요.<br>개발팀이 읽고 고칠게요.</p>${error ? `<p class="report-failure">방금 생긴 문제: ${e(error.message)}</p>` : ''}<form data-form="bug-report"><label class="field"><span>어떤 문제가 있었는지 적어 주세요.</span><textarea name="description" rows="5" maxlength="2000" required placeholder="예: 사진을 올리면 화면이 멈춰요"></textarea></label><p class="help">브라우저 종류와 지금 화면 이름이 함께 전송돼요. 개발팀만 볼 수 있어요.</p><p class="form-error" role="alert"></p><div class="button-row"><button type="submit" class="button primary">보내기${icon('arrow')}</button><button type="button" class="button quiet" data-action="close-modal">취소</button></div></form>`;
}
