import { api } from '../api.js';
import {
  escapeHtml,
  imageMarkup,
  formatDateRange,
  formatDateTime,
  formatNumber,
  fromDateTimeLocal,
  isInPersonType,
  pointsLabel,
  statusClass,
  statusLabel,
  toDateTimeLocal,
  typeLabel,
  verdictLabel,
} from '../helpers.js';
import {
  confirmDialog,
  copyToClipboard,
  emptyState,
  icon,
  loadingBlock,
  openModal,
  statCard,
  toast,
  typePill,
} from '../ui.js';

const EDITABLE_STATUSES = new Set(['PENDING_MODERATION', 'PUBLISHED', 'NEEDS_REVISION']);

function accessDenied() {
  return `
    <div class="access-note">
      <h2>Раздел доступен организаторам</h2>
      <p>Переключите демо-пользователя на аккаунт организатора, чтобы создавать мероприятия и следить за их статусом.</p>
    </div>
  `;
}

function statusCounts(events) {
  return {
    total: events.length,
    published: events.filter((event) => event.status === 'PUBLISHED').length,
    revision: events.filter((event) => event.status === 'NEEDS_REVISION').length,
    pending: events.filter((event) => event.status === 'PENDING_MODERATION').length,
  };
}

function organizerCommentTitle(event) {
  return event?.decisionSource === 'AGENT' ? 'Замечание ИИ-агента' : 'Комментарий модератора';
}

function organizerCard(event) {
  const version = event.versionData ?? {};
  const comment = event.organizerComment || event.denyReason;
  return `
    <a class="organizer-card" href="#/organizer/${encodeURIComponent(event.id)}">
      <div class="organizer-card__top">
        <span class="${statusClass(event.status)}">${escapeHtml(statusLabel(event.status))}</span>
        <span class="muted tiny">v${event.currentVersion}</span>
      </div>
      <h3>${escapeHtml(version.title || 'Мероприятие')}</h3>
      <div class="row" style="gap:6px">${typePill(version.verificationType)}<span class="pill">${escapeHtml(pointsLabel(version.points))}</span></div>
      <div class="organizer-card__meta">${escapeHtml(formatDateRange(version.startsAt, version.endsAt))}</div>
      ${comment ? `<div class="alert alert--warning small">${escapeHtml(comment)}</div>` : ''}
      <div class="organizer-card__footer">
        <span class="muted tiny">${escapeHtml(version.slots != null ? `${version.slots} мест` : '')}</span>
        <span class="text-link small">Открыть →</span>
      </div>
    </a>
  `;
}

export async function renderOrganizerList(ctx) {
  if (!ctx.me.permissions.includes('EVENT_VIEW_OWN')) {
    document.querySelector('[data-view]').innerHTML = accessDenied();
    return;
  }

  const view = document.querySelector('[data-view]');
  view.innerHTML = loadingBlock('Загружаем ваши мероприятия…');

  let events;
  try {
    events = await api('/organizer/events');
  } catch (error) {
    view.innerHTML = emptyState('Не удалось загрузить мероприятия', error.message);
    return;
  }
  events = Array.isArray(events) ? events : [];
  events = events.slice().sort((left, right) => {
    const leftDate = left.versionData?.startsAt ? new Date(left.versionData.startsAt) : 0;
    const rightDate = right.versionData?.startsAt ? new Date(right.versionData.startsAt) : 0;
    return rightDate - leftDate;
  });
  const counts = statusCounts(events);

  view.innerHTML = `
    <div class="page-head">
      <div>
        <h1>Мои мероприятия</h1>
        <p>Создавайте городские события. Скрипты проверяют заявку сразу, ИИ-агент — в фоне, финальное решение принимает модератор.</p>
      </div>
      <a class="btn btn--accent" href="#/organizer/new">${icon('plus', 18)} Создать мероприятие</a>
    </div>

    <div class="row" style="margin-bottom:18px">
      ${statCard('всего', counts.total, 'clipboard')}
      ${statCard('опубликовано', counts.published, 'check')}
      ${statCard('ожидают модератора', counts.pending, 'shield')}
      ${statCard('на доработке', counts.revision, 'alert')}
    </div>

    <div class="toolbar">
      <div class="segmented" data-organizer-tabs>
        <button type="button" class="is-active" data-status="ALL">Все</button>
        <button type="button" data-status="CHECKING">Проверяются</button>
        <button type="button" data-status="PENDING_MODERATION">Ожидают модератора</button>
        <button type="button" data-status="PUBLISHED">Опубликованы</button>
        <button type="button" data-status="NEEDS_REVISION">На доработке</button>
        <button type="button" data-status="DENIED">Отклонены</button>
      </div>
    </div>

    <div class="organizer-grid" data-organizer-grid>
      ${events.map((event) => `
        <div data-organizer-card data-status="${escapeHtml(event.status)}">${organizerCard(event)}</div>
      `).join('')}
    </div>
    <div data-organizer-empty hidden>${emptyState('Нет мероприятий в этом статусе', 'Попробуйте выбрать другой фильтр.')}</div>
    ${events.length === 0 ? emptyState('У вас пока нет мероприятий', 'Создайте первое городское событие — проверка запустится автоматически.', '<a class="btn btn--accent" href="#/organizer/new">Создать мероприятие</a>') : ''}
  `;

  const tabs = view.querySelector('[data-organizer-tabs]');
  const cards = Array.from(view.querySelectorAll('[data-organizer-card]'));
  const empty = view.querySelector('[data-organizer-empty]');
  tabs?.addEventListener('click', (event) => {
    const button = event.target.closest('[data-status]');
    if (!button) {
      return;
    }
    tabs.querySelectorAll('[data-status]').forEach((item) => item.classList.toggle('is-active', item === button));
    let visible = 0;
    cards.forEach((card) => {
      const show = button.dataset.status === 'ALL' || card.dataset.status === button.dataset.status;
      card.hidden = !show;
      if (show) {
        visible += 1;
      }
    });
    if (empty) {
      empty.hidden = visible !== 0;
    }
  });
}

function statusBanner(event) {
  const failures = Array.isArray(event.checkFailures) ? event.checkFailures : [];
  const warnings = Array.isArray(event.warnings) ? event.warnings : [];
  let text = '';
  if (event.status === 'CHECKING') {
    text = 'Заявка проверяется. Скрипты уже пройдены, ждём ответ ИИ-агента — обычно это занимает несколько секунд, при локальной модели — до нескольких минут.';
  } else if (event.status === 'PENDING_MODERATION') {
    text = 'ИИ-проверка пройдена. Мероприятие ждёт решения модератора — только после его разрешения оно появится в каталоге.';
  } else if (event.status === 'PUBLISHED') {
    text = 'Мероприятие опубликовано и доступно жителям в каталоге.';
  } else if (event.status === 'NEEDS_REVISION') {
    text = 'Модератор вернул мероприятие на доработку. Исправьте замечания и сохраните новую версию.';
  } else if (event.status === 'DENIED') {
    text = 'Мероприятие отклонено. Редактирование недоступно; причина отказа сохранена в карточке.';
  }

  return `
    <section class="status-banner">
      <div class="status-banner__top">
        <span class="${statusClass(event.status)}">${escapeHtml(statusLabel(event.status))}</span>
        ${event.verdict ? `<span class="pill">${escapeHtml(verdictLabel(event.verdict))}</span>` : ''}
        ${event.decisionSource ? `<span class="pill">${escapeHtml(event.decisionSource === 'AGENT' ? 'рекомендация ИИ' : event.decisionSource === 'MODERATOR' ? 'решение модератора' : 'скрипт')}</span>` : ''}
      </div>
      <div class="status-banner__body">${escapeHtml(text)}</div>
      ${event.organizerComment ? `<div class="alert alert--warning" style="margin-top:14px"><strong>${organizerCommentTitle(event)}</strong>${escapeHtml(event.organizerComment)}</div>` : ''}
      ${event.denyReason ? `<div class="alert alert--danger" style="margin-top:14px"><strong>Причина отказа</strong>${escapeHtml(event.denyReason)}</div>` : ''}
      ${failures.length > 0 ? `
        <div class="alert alert--danger" style="margin-top:14px">
          <strong>Проверки не пройдены</strong>
          <div class="check-list">
            ${failures.map((failure) => `<div class="check-item">${icon('alert', 16)}<span>${escapeHtml(failure.message || failure.code)}</span></div>`).join('')}
          </div>
        </div>
      ` : ''}
      ${warnings.length > 0 ? `
        <div class="alert alert--warning" style="margin-top:14px">
          <strong>Предупреждения</strong>
          ${warnings.map((warning) => `<div>${escapeHtml(warning)}</div>`).join('')}
        </div>
      ` : ''}
      ${event.status === 'CHECKING' ? '<button class="btn btn--secondary btn--small" style="margin-top:14px" type="button" data-refresh>‣ Обновить статус</button>' : ''}
    </section>
  `;
}

function detailFacts(event) {
  const version = event.versionData ?? {};
  const items = [
    ['Тип', typeLabel(version.verificationType)],
    ['Баллы', pointsLabel(version.points)],
    ['Даты', formatDateRange(version.startsAt, version.endsAt)],
    ['Версия', `v${event.currentVersion}`],
  ];
  if (isInPersonType(version.verificationType)) {
    items.push(['Мест', String(version.slots ?? '—')]);
  }
  if (version.verificationType === 'SECRET_WORD') {
    items.push(['Секретное слово', version.secretWord || '—']);
  }
  return items;
}

function versionsPanel(event) {
  const versions = Array.isArray(event.versionHistory) ? event.versionHistory : [];
  if (versions.length === 0) {
    return '';
  }
  return `
    <section class="event-card-panel">
      <h2>История версий</h2>
      <div class="history-list">
        ${versions.slice().reverse().map((version) => `
          <div class="history-item ${version.version === event.currentVersion ? 'is-current' : ''}">
            <div class="history-item__head">
              <strong>Версия ${version.version}</strong>
              <span class="pill">${escapeHtml(version.status)}</span>
            </div>
            <div class="history-item__meta">${escapeHtml(version.title)} · ${escapeHtml(formatDateTime(version.createdAt))} · ${escapeHtml(typeLabel(version.verificationType))} · ${escapeHtml(pointsLabel(version.points))}</div>
          </div>
        `).join('')}
      </div>
    </section>
  `;
}

function participantsPanel(event) {
  const participants = Array.isArray(event.participants) ? event.participants : [];
  const registrations = Array.isArray(event.registrations) ? event.registrations : [];
  return `
    <section class="event-card-panel">
      <h2>Участники и записи</h2>
      ${participants.length === 0 && registrations.length === 0
        ? '<p class="muted small">Пока нет подтверждённых участий и записей.</p>'
        : ''}
      ${participants.length > 0 ? `
        <h3 class="small semibold" style="margin-top:16px">Подтвердили участие</h3>
        <div class="table-wrap">
          <table class="table">
            <thead><tr><th>Участник</th><th>Статус</th><th>Баллы</th><th>Когда</th></tr></thead>
            <tbody>
              ${participants.map((participant) => `
                <tr>
                  <td><strong>${escapeHtml(participant.displayName)}</strong><div class="muted tiny">@${escapeHtml(participant.userId)}</div></td>
                  <td>${escapeHtml(participant.status)}</td>
                  <td>+${formatNumber(participant.pointsAccrued)}</td>
                  <td>${escapeHtml(formatDateTime(participant.participatedAt))}</td>
                </tr>
              `).join('')}
            </tbody>
          </table>
        </div>
      ` : ''}
      ${registrations.length > 0 ? `
        <h3 class="small semibold" style="margin-top:16px">Записи на мероприятие</h3>
        <div class="table-wrap">
          <table class="table">
            <thead><tr><th>Житель</th><th>Статус</th><th>Записан</th></tr></thead>
            <tbody>
              ${registrations.map((registration) => `
                <tr>
                  <td><strong>${escapeHtml(registration.displayName)}</strong><div class="muted tiny">@${escapeHtml(registration.userId)}</div></td>
                  <td>${escapeHtml(registration.status)}</td>
                  <td>${escapeHtml(formatDateTime(registration.registeredAt))}</td>
                </tr>
              `).join('')}
            </tbody>
          </table>
        </div>
      ` : ''}
    </section>
  `;
}

async function generateQrToken(event, button) {
  const confirmed = await confirmDialog({
    title: 'Сгенерировать QR-код?',
    message: 'Предыдущий QR-токен будет аннулирован. Жители, у которых он сохранён, не смогут по нему отметиться.',
    confirmLabel: 'Сгенерировать',
  });
  if (!confirmed) {
    return;
  }
  button.disabled = true;
  try {
    const token = await api(`/organizer/events/${encodeURIComponent(event.id)}/qr-token`, { method: 'POST' });
    openModal({
      title: 'QR-токен мероприятия',
      subtitle: 'Покажите этот токен на площадке или распечатайте QR-код',
      body: `
        <div class="stack">
          <div class="alert"><strong>Как это работает</strong>Житель вводит токен в карточке мероприятия и подтверждает участие. Токен действует до перегенерации.</div>
          <div class="qr-token-box__value mono">${escapeHtml(token.token)}</div>
        </div>
      `,
      footer: '<div class="row" style="justify-content:flex-end"><button class="btn btn--accent" type="button" data-copy-token>Скопировать токен</button></div>',
    });
    document.querySelector('[data-copy-token]')?.addEventListener('click', async () => {
      const copied = await copyToClipboard(token.token);
      toast(copied ? 'Токен скопирован' : 'Не удалось скопировать', copied ? 'success' : 'error');
    });
  } catch (error) {
    toast(error.message, 'error');
  } finally {
    button.disabled = false;
  }
}

export async function renderOrganizerDetail(ctx, eventId) {
  if (!ctx.me.permissions.includes('EVENT_VIEW_OWN')) {
    document.querySelector('[data-view]').innerHTML = accessDenied();
    return;
  }

  const view = document.querySelector('[data-view]');
  view.innerHTML = loadingBlock('Загружаем мероприятие…');

  let event;
  try {
    event = await api(`/organizer/events/${encodeURIComponent(eventId)}`);
  } catch (error) {
    view.innerHTML = `
      <div class="breadcrumbs"><a href="#/organizer">Мои мероприятия</a><span>/</span><span>Мероприятие</span></div>
      ${emptyState('Не удалось открыть мероприятие', error.message, '<a class="btn btn--secondary" href="#/organizer">Вернуться</a>')}
    `;
    return;
  }

  const version = event.versionData ?? {};
  const ended = version.endsAt && new Date(version.endsAt) < new Date();
  const canEdit = EDITABLE_STATUSES.has(event.status) && !ended;
  const isQr = version.verificationType === 'QR';
  const locked = Array.isArray(event.lockedFields) ? event.lockedFields : [];

  view.innerHTML = `
    <div class="breadcrumbs">
      <a href="#/organizer">Мои мероприятия</a><span>/</span><span>${escapeHtml(version.title || 'Мероприятие')}</span>
    </div>
    <div class="page-head">
      <div>
        <h1>${escapeHtml(version.title || 'Мероприятие')}</h1>
        <p>Версия ${event.currentVersion} · ${escapeHtml(typeLabel(version.verificationType))}</p>
      </div>
      <div class="row">
        ${canEdit ? `<a class="btn btn--secondary" href="#/organizer/${encodeURIComponent(event.id)}/edit">${icon('edit', 18)} Редактировать</a>` : ''}
        ${isQr ? '<button class="btn btn--accent" type="button" data-generate-qr>' + icon('qr', 18) + ' QR-токен</button>' : ''}
      </div>
    </div>

    ${statusBanner(event)}

    ${locked.length > 0 ? `<div class="alert" style="margin-top:16px"><strong>Заблокированные поля</strong>После первого участия нельзя менять: ${escapeHtml(locked.join(', '))}.</div>` : ''}

    <div class="event-layout" style="margin-top:16px">
      <div class="event-main">
        <section class="event-cover" style="min-height:300px">
          ${imageMarkup(version.imageUrl, version.verificationType, version.title)}
          <div class="event-cover__content">
            <span class="pill pill--dark">${escapeHtml(typeLabel(version.verificationType))}</span>
            <h1>${escapeHtml(version.title)}</h1>
            <div class="event-cover__meta">
              <span>${icon('calendar', 16)} ${escapeHtml(formatDateRange(version.startsAt, version.endsAt))}</span>
              <span>${icon('star', 16)} ${escapeHtml(pointsLabel(version.points))}</span>
            </div>
          </div>
        </section>
        <section class="event-card-panel">
          <h2>Описание</h2>
          <p class="event-description">${escapeHtml(version.description || 'Описание не заполнено.')}</p>
          <div class="fact-list">
            ${detailFacts(event).map(([label, value]) => `
              <div class="fact"><div class="fact__label">${escapeHtml(label)}</div><div class="fact__value">${escapeHtml(value)}</div></div>
            `).join('')}
          </div>
        </section>
        ${versionsPanel(event)}
      </div>
      <aside class="event-aside">
        <section class="event-card-panel">
          <h2>Сводка</h2>
          <div class="fact-list">
            <div class="fact"><div class="fact__label">Участники</div><div class="fact__value">${formatNumber(event.participants?.length ?? 0)}</div></div>
            <div class="fact"><div class="fact__label">Записи</div><div class="fact__value">${formatNumber(event.registrations?.length ?? 0)}</div></div>
          </div>
          ${isQr ? `<div class="alert small" style="margin-top:14px">Сгенерируйте QR-токен и передайте его участникам на площадке.</div>` : ''}
        </section>
        ${event.organizerComment ? `<section class="event-card-panel"><h2>${organizerCommentTitle(event)}</h2><div class="alert alert--warning">${escapeHtml(event.organizerComment)}</div></section>` : ''}
        ${event.denyReason ? `<section class="event-card-panel"><h2>Причина отказа</h2><div class="alert alert--danger">${escapeHtml(event.denyReason)}</div></section>` : ''}
      </aside>
    </div>

    ${participantsPanel(event)}
  `;

  view.querySelector('[data-generate-qr]')?.addEventListener('click', (clickEvent) => generateQrToken(event, clickEvent.currentTarget));
  view.querySelector('[data-refresh]')?.addEventListener('click', () => renderOrganizerDetail(ctx, event.id));
}

function questionBlock(question, index) {
  const options = Array.isArray(question?.options) ? question.options : [];
  return `
    <div class="builder-question" data-question-block data-index="${index}" data-original="${escapeHtml(JSON.stringify(question ?? null))}">
      <div class="builder-question__head">
        <strong>Вопрос ${index + 1}</strong>
        <button class="btn btn--ghost btn--small" type="button" data-remove-question>Удалить</button>
      </div>
      <div class="builder-grid">
        <label class="field">
          <span>Текст вопроса</span>
          <input class="input" data-question-text value="${escapeHtml(question?.text ?? '')}" placeholder="Например, что нужно обновить в первую очередь?">
        </label>
        <label class="field">
          <span>Тип</span>
          <select class="select" data-question-type>
            <option value="SINGLE_CHOICE" ${question?.type !== 'MULTI_CHOICE' ? 'selected' : ''}>Один вариант</option>
            <option value="MULTI_CHOICE" ${question?.type === 'MULTI_CHOICE' ? 'selected' : ''}>Несколько вариантов</option>
          </select>
        </label>
        <label class="checkbox" style="padding-bottom:10px">
          <input type="checkbox" data-question-required ${question?.required !== false ? 'checked' : ''}>
          <span>Обязательный</span>
        </label>
      </div>
      <label class="field builder-options">
        <span>Варианты ответа — по одному в строке</span>
        <textarea class="textarea" data-question-options rows="3" placeholder="Освещение&#10;Скамейки">${escapeHtml(options.map((option) => option.text).join('\n'))}</textarea>
      </label>
    </div>
  `;
}

export async function renderOrganizerForm(ctx, eventId = null) {
  const isEdit = Boolean(eventId);
  if (!ctx.me.permissions.includes(isEdit ? 'EVENT_EDIT_OWN' : 'EVENT_CREATE')) {
    document.querySelector('[data-view]').innerHTML = accessDenied();
    return;
  }

  const view = document.querySelector('[data-view]');
  let detail = null;
  if (isEdit) {
    view.innerHTML = loadingBlock('Загружаем мероприятие…');
    try {
      detail = await api(`/organizer/events/${encodeURIComponent(eventId)}`);
    } catch (error) {
      view.innerHTML = emptyState('Не удалось открыть мероприятие', error.message, '<a class="btn btn--secondary" href="#/organizer">Вернуться</a>');
      return;
    }
    const endsAt = detail.versionData?.endsAt ? new Date(detail.versionData.endsAt) : null;
    if (detail.status === 'CHECKING') {
      view.innerHTML = `
        <div class="breadcrumbs"><a href="#/organizer">Мои мероприятия</a><span>/</span><span>Редактирование</span></div>
        ${emptyState('Мероприятие сейчас проверяется', 'Дождитесь завершения проверки и попробуйте снова.', `<a class="btn btn--secondary" href="#/organizer/${encodeURIComponent(eventId)}">Вернуться к мероприятию</a>`)}
      `;
      return;
    }
    if (endsAt && endsAt < new Date()) {
      view.innerHTML = `
        <div class="breadcrumbs"><a href="#/organizer">Мои мероприятия</a><span>/</span><span>Редактирование</span></div>
        ${emptyState('Мероприятие уже завершилось', 'Завершённые мероприятия нельзя редактировать.', `<a class="btn btn--secondary" href="#/organizer/${encodeURIComponent(eventId)}">Вернуться к мероприятию</a>`)}
      `;
      return;
    }
    if (!EDITABLE_STATUSES.has(detail.status)) {
      view.innerHTML = `
        <div class="breadcrumbs"><a href="#/organizer">Мои мероприятия</a><span>/</span><span>Редактирование</span></div>
        ${emptyState(
          'Редактирование недоступно',
          detail.status === 'DENIED'
            ? 'Отклонённую заявку нельзя редактировать. Причина отказа доступна в карточке мероприятия.'
            : 'Мероприятие в текущем статусе нельзя редактировать.',
          `<a class="btn btn--secondary" href="#/organizer/${encodeURIComponent(eventId)}">Вернуться к мероприятию</a>`
        )}
      `;
      return;
    }
  }

  const version = detail?.versionData ?? {};
  const locked = new Set(Array.isArray(detail?.lockedFields) ? detail.lockedFields : []);
  const activeType = version.verificationType || 'SURVEY';
  const surveyQuestions = Array.isArray(version.surveyQuestions) && version.surveyQuestions.length > 0
    ? version.surveyQuestions
    : [{ id: 'q1', text: '', type: 'SINGLE_CHOICE', required: true, options: [{ id: 'o1', text: '' }, { id: 'o2', text: '' }] }];
  const now = new Date();
  const defaultStart = new Date(now.getTime() + 24 * 60 * 60 * 1000);
  const defaultEnd = new Date(now.getTime() + 3 * 24 * 60 * 60 * 1000);
  const startsAt = version.startsAt ? toDateTimeLocal(version.startsAt) : toDateTimeLocal(defaultStart.toISOString());
  const endsAt = version.endsAt ? toDateTimeLocal(version.endsAt) : toDateTimeLocal(defaultEnd.toISOString());
  const started = Boolean(version.startsAt && new Date(version.startsAt) <= now);
  let questionNumber = surveyQuestions.length;

  view.innerHTML = `
    <div class="breadcrumbs">
      <a href="#/organizer">Мои мероприятия</a><span>/</span><span>${isEdit ? 'Редактирование' : 'Новое мероприятие'}</span>
    </div>
    <div class="page-head">
      <div>
        <h1>${isEdit ? 'Редактировать мероприятие' : 'Новое мероприятие'}</h1>
        <p>Заполните карточку. После сохранения скрипты проверят заявку, затем ИИ-агент оценит её в фоне.</p>
      </div>
      <a class="btn btn--secondary" href="${isEdit ? `#/organizer/${encodeURIComponent(eventId)}` : '#/organizer'}">Отмена</a>
    </div>
    <div data-form-error></div>
    <form class="form-panel" data-organizer-form>
      <div class="form-grid">
        <label class="field full">
          <span>Название</span>
          <input class="input" name="title" required maxlength="200" value="${escapeHtml(version.title ?? '')}" placeholder="Например, субботник в парке Горького">
        </label>
        <label class="field full">
          <span>Описание</span>
          <textarea class="textarea" name="description" required maxlength="3000" placeholder="Что нужно сделать, где собраться, что взять с собой">${escapeHtml(version.description ?? '')}</textarea>
        </label>
        <label class="field full">
          <span>Ссылка на картинку (необязательно)</span>
          <input class="input" name="imageUrl" type="url" maxlength="2048" value="${escapeHtml(version.imageUrl ?? '')}" placeholder="https://cdn.example.com/event.jpg">
          <small>Внешний http(s)-адрес. Жители увидят картинку в каталоге.</small>
        </label>
      </div>

      <div class="form-section">
        <div class="form-section__title">Параметры участия</div>
        <div class="form-grid form-grid--three">
          <label class="field">
            <span>Баллы за участие</span>
            <input class="input" name="points" type="number" min="1" max="100" required value="${escapeHtml(version.points ?? 10)}" ${locked.has('points') ? 'disabled' : ''}>
            ${locked.has('points') ? '<small>Поле заблокировано после первого участия.</small>' : ''}
          </label>
          <label class="field">
            <span>Тип подтверждения</span>
            <select class="select" name="verificationType" ${locked.has('verificationType') ? 'disabled' : ''}>
              <option value="SURVEY" ${activeType === 'SURVEY' ? 'selected' : ''}>Опрос</option>
              <option value="QR" ${activeType === 'QR' ? 'selected' : ''}>${escapeHtml(typeLabel('QR'))}</option>
              <option value="SECRET_WORD" ${activeType === 'SECRET_WORD' ? 'selected' : ''}>${escapeHtml(typeLabel('SECRET_WORD'))}</option>
            </select>
            ${locked.has('verificationType') ? '<small>Поле заблокировано после первого участия.</small>' : ''}
          </label>
          <label class="field">
            <span>Начало</span>
            <input class="input" name="startsAt" type="datetime-local" required value="${escapeHtml(startsAt)}" ${started ? 'disabled' : ''}>
            ${started ? '<small>Мероприятие уже началось, дату начала менять нельзя.</small>' : ''}
          </label>
          <label class="field">
            <span>Окончание</span>
            <input class="input" name="endsAt" type="datetime-local" required value="${escapeHtml(endsAt)}">
          </label>
        </div>
      </div>

      <div class="form-section">
        <div class="form-section__title">Подтверждение участия</div>
        <div data-in-person-slots ${activeType === 'SURVEY' ? 'hidden' : ''}>
          <label class="field" style="max-width:320px">
            <span>Количество мест</span>
            <input class="input" name="slots" type="number" min="1" value="${escapeHtml(version.slots ?? 10)}" ${locked.has('slots') ? 'disabled' : ''}>
            <small>Жители смогут записаться заранее и в первый час после начала, пока есть свободные места. Для QR walk-in доступен за 30 минут до конца.</small>
          </label>
        </div>
        <div data-type-section="SURVEY" ${activeType === 'SURVEY' ? '' : 'hidden'}>
          <div class="alert small" style="margin-bottom:14px">Опрос состоит из закрытых вопросов. Сейчас поддерживаются один или несколько вариантов ответа.</div>
          <div class="questions-builder" data-questions-builder>
            ${surveyQuestions.map((question, index) => questionBlock(question, index)).join('')}
          </div>
          ${locked.has('surveyQuestions') ? '<div class="alert alert--warning" style="margin-top:12px">Вопросы заблокированы после первого участия.</div>' : ''}
          <button class="btn btn--secondary btn--small" style="margin-top:12px" type="button" data-add-question ${locked.has('surveyQuestions') ? 'disabled' : ''}>${icon('plus', 16)} Добавить вопрос</button>
        </div>
        <div data-type-section="SECRET_WORD" ${activeType === 'SECRET_WORD' ? '' : 'hidden'}>
          <label class="field" style="max-width:420px">
            <span>Секретное слово</span>
            <input class="input" name="secretWord" maxlength="100" value="${escapeHtml(version.secretWord ?? '')}" ${locked.has('secretWord') ? 'disabled' : ''}>
            <small>Слово видно только вам и модератору. Не повторяйте его в названии или описании.</small>
          </label>
        </div>
      </div>

      <div class="form-actions" style="margin-top:22px">
        <button class="btn btn--accent" type="submit">${isEdit ? 'Сохранить новую версию' : 'Отправить на проверку'}</button>
        <a class="btn btn--secondary" href="${isEdit ? `#/organizer/${encodeURIComponent(eventId)}` : '#/organizer'}">Отмена</a>
      </div>
    </form>
  `;

  const form = view.querySelector('[data-organizer-form]');
  const typeSelect = form.querySelector('[name=verificationType]');
  const syncSections = () => {
    const survey = typeSelect.value === 'SURVEY';
    form.querySelectorAll('[data-type-section]').forEach((section) => {
      section.hidden = section.dataset.typeSection !== typeSelect.value;
    });
    const slotsSection = form.querySelector('[data-in-person-slots]');
    if (slotsSection) {
      slotsSection.hidden = survey;
    }
  };
  typeSelect?.addEventListener('change', syncSections);
  syncSections();

  const builder = form.querySelector('[data-questions-builder]');
  if (locked.has('surveyQuestions')) {
    builder?.querySelectorAll('input, textarea, select, button').forEach((control) => {
      control.disabled = true;
    });
  }
  form.querySelector('[data-add-question]')?.addEventListener('click', () => {
    if (locked.has('surveyQuestions')) {
      return;
    }
    const wrapper = document.createElement('div');
    wrapper.innerHTML = questionBlock({ text: '', type: 'SINGLE_CHOICE', required: true, options: [] }, questionNumber);
    const block = wrapper.firstElementChild;
    builder.append(block);
    questionNumber += 1;
    block.querySelector('[data-remove-question]')?.addEventListener('click', () => block.remove());
    block.querySelector('[data-question-text]')?.focus();
  });

  builder?.querySelectorAll('[data-remove-question]').forEach((button) => {
    button.addEventListener('click', () => {
      if (locked.has('surveyQuestions')) {
        return;
      }
      if (builder.querySelectorAll('[data-question-block]').length <= 1) {
        toast('Нужен хотя бы один вопрос', 'warning');
        return;
      }
      button.closest('[data-question-block]')?.remove();
    });
  });

  form.addEventListener('submit', async (submitEvent) => {
    submitEvent.preventDefault();
    const formData = new FormData(form);
    const errorBox = view.querySelector('[data-form-error]');
    errorBox.innerHTML = '';
    const type = typeSelect.value;
    const title = formData.get('title')?.toString().trim();
    const description = formData.get('description')?.toString().trim();
    const imageUrl = formData.get('imageUrl')?.toString().trim() || null;
    const points = Number(form.querySelector('[name=points]')?.value);
    const startsAtInput = form.querySelector('[name=startsAt]')?.value ?? '';
    const endsAtInput = form.querySelector('[name=endsAt]')?.value ?? '';
    const startsAt = isEdit && version.startsAt && startsAtInput === toDateTimeLocal(version.startsAt)
      ? version.startsAt
      : fromDateTimeLocal(startsAtInput);
    const endsAt = isEdit && version.endsAt && endsAtInput === toDateTimeLocal(version.endsAt)
      ? version.endsAt
      : fromDateTimeLocal(endsAtInput);

    const fail = (message) => {
      errorBox.innerHTML = `<div class="alert alert--danger" style="margin-bottom:16px"><strong>Проверьте форму</strong>${escapeHtml(message)}</div>`;
      window.scrollTo({ top: 0, behavior: 'smooth' });
    };

    if (!title || !description) {
      fail('Заполните название и описание.');
      return;
    }
    if (!Number.isFinite(points) || points < 1 || points > 100) {
      fail('Баллы должны быть числом от 1 до 100.');
      return;
    }
    if (!startsAt || !endsAt) {
      fail('Укажите даты начала и окончания.');
      return;
    }
    if (new Date(endsAt) <= new Date(startsAt)) {
      fail('Окончание должно быть позже начала.');
      return;
    }

    const payload = {
      title,
      description,
      imageUrl,
      points,
      startsAt,
      endsAt,
      verificationType: type,
      secretWord: null,
      slots: null,
      surveyQuestions: null,
    };

    if (type === 'SURVEY') {
      const questions = Array.from(form.querySelectorAll('[data-question-block]')).map((block, index) => {
        const text = block.querySelector('[data-question-text]')?.value.trim() ?? '';
        const type = block.querySelector('[data-question-type]')?.value ?? 'SINGLE_CHOICE';
        const options = (block.querySelector('[data-question-options]')?.value ?? '')
          .split('\n')
          .map((option) => option.trim())
          .filter(Boolean);
        let original = null;
        try {
          original = JSON.parse(block.dataset.original || 'null');
        } catch {
          original = null;
        }
        const keepQuestionId = original && original.text === text && original.type === type;
        return {
          id: keepQuestionId ? original.id : `q${index + 1}`,
          text,
          type,
          required: Boolean(block.querySelector('[data-question-required]')?.checked),
          options: options.map((option, optionIndex) => {
            const sameOption = original?.options?.find((candidate) => candidate.text === option);
            return { id: sameOption?.id ?? `o${index + 1}_${optionIndex + 1}`, text: option };
          }),
        };
      });
      if (questions.length === 0) {
        fail('Добавьте хотя бы один вопрос.');
        return;
      }
      for (const [index, question] of questions.entries()) {
        if (!question.text) {
          fail(`Заполните текст вопроса ${index + 1}.`);
          return;
        }
        if (question.options.length < 2) {
          fail(`Добавьте хотя бы два варианта ответа к вопросу ${index + 1}.`);
          return;
        }
      }
      payload.surveyQuestions = questions;
    } else if (type === 'QR' || type === 'SECRET_WORD') {
      const slots = Number(form.querySelector('[name=slots]')?.value);
      if (!Number.isInteger(slots) || slots < 1) {
        fail('Количество мест должно быть целым числом больше нуля.');
        return;
      }
      payload.slots = slots;
      if (type === 'SECRET_WORD') {
        const secretWord = form.querySelector('[name=secretWord]')?.value.trim() ?? '';
        if (!secretWord) {
          fail('Введите секретное слово.');
          return;
        }
        payload.secretWord = secretWord;
      }
    }

    const submitButton = form.querySelector('button[type=submit]');
    submitButton.disabled = true;
    try {
      const result = await api(isEdit ? `/organizer/events/${encodeURIComponent(eventId)}` : '/organizer/events', {
        method: isEdit ? 'PUT' : 'POST',
        body: payload,
      });
      toast(isEdit ? 'Новая версия сохранена и отправлена на проверку' : 'Мероприятие создано и отправлено на проверку', 'success');
      window.location.hash = `#/organizer/${encodeURIComponent(result.id)}`;
    } catch (error) {
      fail(error.message);
      submitButton.disabled = false;
    }
  });
}
