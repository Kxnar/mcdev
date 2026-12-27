// Paused Heliograph client, Minecraft 26.4.1. Each example starts from the same
// kiln state. Bounds are from mcdev tree, whose coordinates use a GUI scale of 2.
// The images are lossless crops of mcdev shot, before and after each command.
const examples = [
  {
    id: 'gauge',
    name: 'Read the gauge',
    from: 'Gauge', to: 'Tooltip',
    bounds: [138, 56, 10, 50],
    command: 'mcdev hover part heliograph:kiln.light_store --revision 24',
    before: 'A partly filled light gauge',
    after: 'The tooltip shows 1,198 of 1,600 lumens',
    result: 'Hovering over the gauge shows how many lumens the kiln has stored.'
  },
  {
    id: 'input',
    name: 'Take raw copper',
    from: '23 pieces', to: 'Empty',
    bounds: [172, 71, 18, 18],
    command: 'mcdev click slot 0 --hold shift --revision 24',
    before: '23 raw copper in the input slot',
    after: 'An empty input slot',
    result: 'Shift-clicking slot 0 moves the raw copper to the player’s hotbar.'
  },
  {
    id: 'smelt',
    name: 'Smelt copper',
    from: '7 ingots', to: '8 ingots',
    bounds: [198, 73, 32, 14],
    command: 'mcdev step 35',
    before: '23 raw copper and 7 ingots',
    after: '22 raw copper and 8 ingots',
    result: 'After 35 ticks the game pauses again so the agent can check the output.'
  },
  {
    id: 'output',
    name: 'Take the ingots',
    from: '7 ingots', to: 'Empty',
    bounds: [236, 71, 18, 18],
    command: 'mcdev click slot 1 --hold shift --revision 24',
    before: '7 ingots in the output slot',
    after: 'An empty output slot',
    result: 'Shift-clicking slot 1 takes the whole stack of ingots and leaves the raw copper in place.'
  },
  {
    id: 'powered',
    name: 'Require redstone',
    from: 'Always', to: 'Powered',
    bounds: [274, 72, 16, 16],
    command: 'mcdev click part heliograph:kiln.mode.powered --revision 24',
    before: 'Always active is selected',
    after: 'The redstone torch is selected',
    result: 'The agent clicks the torch by name to make the kiln wait for a redstone signal.'
  }
];

const byId = id => document.getElementById(id);
const kiln = document.querySelector('.kiln');
const markers = examples.map(({ id, name, bounds }, index) => {
  const button = document.createElement('button');
  button.type = 'button';
  button.className = `marker ${id}`;
  button.setAttribute('aria-label', name);
  button.setAttribute('aria-pressed', 'false');
  const [x, y, w, h] = bounds.map(n => n * 2);
  // Origin of the 348 × 328 crop in the original 854 × 480 frame.
  button.style.left = (x + w / 2 - 252) / 348 * 100 + '%';
  button.style.top = (y + h / 2 - 76) / 328 * 100 + '%';
  button.addEventListener('click', () => select(index));
  button.addEventListener('keydown', event => {
    if (event.key !== 'ArrowRight' && event.key !== 'ArrowLeft') return;
    event.preventDefault();
    const direction = event.key === 'ArrowRight' ? 1 : -1;
    const next = (index + direction + examples.length) % examples.length;
    markers[next].focus();
    select(next);
  });
  kiln.append(button);
  return button;
});

let selected = examples.findIndex(example => example.id === 'smelt');
function select(index) {
  selected = index;
  const example = examples[index];
  markers.forEach((button, i) => button.setAttribute('aria-pressed', i === index));
  byId('action').textContent = example.name;
  byId('command').replaceChildren();
  // Keep each flag with its value when the command wraps on a small screen.
  for (const part of example.command.split(/(?= --)/)) {
    const span = document.createElement('span');
    span.textContent = part;
    byId('command').append(span);
  }
  byId('from').textContent = example.from;
  byId('to').textContent = example.to;
  for (const state of ['before', 'after']) {
    const image = byId(state);
    image.src = `media/inspector/${example.id}-${state}.webp`;
    image.alt = example[state];
  }
  byId('result').textContent = example.result;
  byId('announcement').textContent = `${example.name}. ${example.command}. ${example.before}. ${example.after}. ${example.result}`;
}

markers[selected].setAttribute('aria-pressed', 'true');
byId('instruction').textContent = 'Pick a marker to see what the command does.';
document.querySelector('.arrows').hidden = false;
byId('previous').onclick = () => select((selected + examples.length - 1) % examples.length);
byId('next').onclick = () => select((selected + 1) % examples.length);

const copy = byId('copy');
copy.hidden = false;
let reset;
copy.onclick = async () => {
  const prompt = byId('prompt');
  const status = byId('copied');
  clearTimeout(reset);
  try {
    await navigator.clipboard.writeText(prompt.textContent);
    status.textContent = 'Copied';
  } catch {
    window.getSelection().selectAllChildren(prompt);
    status.textContent = 'Copy the selected text manually.';
  }
  reset = setTimeout(() => status.textContent = '', 4000);
};

// The links still open the original files without JS. Only attach the sources
// when someone presses play, including on a direct visit to #film.
for (const link of document.querySelectorAll('.play')) {
  link.addEventListener('click', event => {
    if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    event.preventDefault();
    const video = document.createElement('video');
    video.controls = true;
    video.playsInline = true;
    video.poster = link.querySelector('img').src;
    for (const [src, type] of [
      [link.href.replace(/\.mp4$/, '.webm'), 'video/webm; codecs="vp9"'],
      [link.href, 'video/mp4; codecs="avc1.640028"']
    ]) {
      const source = document.createElement('source');
      source.src = src;
      source.type = type;
      video.append(source);
    }
    video.setAttribute('aria-label', link.nextElementSibling.querySelector('h3').textContent);
    video.addEventListener('play', () => {
      for (const other of document.querySelectorAll('video')) {
        if (other !== video) other.pause();
      }
    });
    const play = () => video.play().catch(() => { /* Native controls remain available. */ });
    // WebKit can wait on the first frame even with the whole clip buffered.
    // Retry once if the clock stays stuck. Keep the same source and position.
    video.addEventListener('waiting', function retryStart() {
      const position = video.currentTime;
      if (position > 0.5 || video.seeking || video.readyState !== video.HAVE_CURRENT_DATA) return;
      video.removeEventListener('waiting', retryStart);
      setTimeout(() => {
        if (video.paused || video.seeking || video.currentTime !== position) return;
        const buffered = video.buffered;
        if (!buffered.length || buffered.start(0) > position || buffered.end(0) < position + 0.5) return;
        video.pause();
        play();
      }, 200);
    });
    link.replaceWith(video);
    video.focus({ preventScroll: true });
    play();
  });
}
