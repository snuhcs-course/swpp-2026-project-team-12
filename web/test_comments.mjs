// Offline checks for the shared comment style, the in-icon comment count and the web bug report payload.
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { commentAuthor, commentBubble, commentList, countBadge, EMPTY_COMMENTS } from './assets/comments.js';
import { reportPayload, reportFormMarkup, failureCause } from './assets/bug-report.js';

test('comments show "이름 · 관계" without repeating a missing or equal relationship', () => {
  assert.equal(commentAuthor({ author_name: '경자', relationship: '할머니' }), '경자 · 할머니');
  assert.equal(commentAuthor({ author_name: '경자', relationship: '' }), '경자');
  assert.equal(commentAuthor({ author_name: '나', relationship: '나' }), '나');
});

test('every comment uses the same escaped bubble, and an empty list invites the first comment', () => {
  const bad = '<img src=x onerror=alert(1)>';
  const markup = commentList([{ author_name: bad, relationship: '손자', text: bad }]);
  assert.match(markup, /class="comment comment-bubble"/);
  assert.doesNotMatch(markup, /<img/);
  assert.equal(commentList([]), `<p class="no-comments">${EMPTY_COMMENTS}</p>`);
  assert.match(commentBubble('준하 · 손자', '잘 먹었어', '오늘'), /<small>오늘<\/small>/);
});

test('the count inside the comment icon hides zero and caps at 99+', () => {
  assert.equal(countBadge(0), '');
  assert.equal(countBadge(undefined), '');
  assert.equal(countBadge(7), '7');
  assert.equal(countBadge(99), '99');
  assert.equal(countBadge(100), '99+');
});

test('bug reports send trimmed text with controlled, bounded context', () => {
  const payload = reportPayload('  사진이 안 올라가요  ', { screen: 'feed', source: 'feed_error', elder: true,
    error: { status: 503, unavailable: true, message: 'secret detail' }, browser: { userAgent: 'x'.repeat(300), platform: 'MacIntel' } });
  assert.equal(payload.description, '사진이 안 올라가요');
  assert.deepEqual({ ...payload.context, device: payload.context.device.length }, {
    screen: 'feed', source: 'feed_error', app_version: 'web', device: 120, os_version: 'MacIntel', elder_mode: true, failure_cause: 'server_503' });
  assert.doesNotMatch(JSON.stringify(payload), /secret detail/);
  assert.equal(failureCause({ status: 0, unavailable: true }), 'connection');
  assert.equal(failureCause(null), '');
});

test('empty or overlong reports are refused on the description field', () => {
  assert.throws(() => reportPayload('   '), error => error.field === 'description');
  assert.throws(() => reportPayload('가'.repeat(2001)), error => error.field === 'description');
  assert.doesNotMatch(reportFormMarkup({ message: '<b>x</b>' }), /<b>/);
});
