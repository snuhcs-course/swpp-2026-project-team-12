// One comment style everywhere (feed sheet, post detail, elderly card, today's question), matching the app.
const e = value => String(value ?? '').replace(/[&<>"']/g, ch => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[ch]);

export const EMPTY_COMMENTS = '첫 댓글을 남겨 주세요.';

/** "이름 · 관계", without repeating a relationship that is missing or equal to the name. */
export function commentAuthor(item) {
  const relation = item.relationship || '';
  return !relation || relation === item.author_name ? item.author_name : `${item.author_name} · ${relation}`;
}

/** `author` is already the label to show; `meta` is trusted markup (dates and the like). */
export function commentBubble(author, text, meta = '') {
  return `<article class="comment comment-bubble"><strong>${e(author)}</strong><p>${e(text)}</p>${meta ? `<small>${meta}</small>` : ''}</article>`;
}

export function commentList(comments, empty = EMPTY_COMMENTS) {
  return comments.length ? comments.map(item => commentBubble(commentAuthor(item), item.text)).join('') : `<p class="no-comments">${e(empty)}</p>`;
}

/** The number drawn inside the speech-bubble icon; nothing when there are no comments yet. */
export function countBadge(count) {
  const value = Number(count) || 0;
  return value <= 0 ? '' : value > 99 ? '99+' : String(value);
}
