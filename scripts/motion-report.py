"""Assemble a self-contained scrubber from PlayerRenderTest outputs."""
from base64 import b64encode
from pathlib import Path
import json

frames = Path(__file__).resolve().parents[1] / "app/build/reports/player"
images = {}
for width in (592, 776):
    images[width] = []
    for number in range(16):
        png = (frames / f"panel-{width}-{number}.png").read_bytes()
        if not png.startswith(b"\x89PNG\r\n\x1a\n"):
            raise ValueError("Missing Android frame")
        images[width].append("data:image/png;base64," + b64encode(png).decode())

page = """<!doctype html><html lang="uk"><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Pixel Capsule · Перевірка руху</title>
<style>
*{box-sizing:border-box}body{background:#151713;color:#f3f5ec;font:16px system-ui;margin:0}
main{max-width:780px;margin:6vh auto;padding:20px}h1{font-size:25px;font-weight:550}
section{display:grid;place-items:start center;background:#606859;border-radius:24px;min-height:255px;padding:0 12px}
img{max-width:100%}button,select{font:inherit;border:0;border-radius:24px;padding:12px;background:#d6e5a8;color:#192013}
input{width:100%;accent-color:#d6e5a8;margin:24px 0}nav{display:flex;align-items:center;gap:10px;flex-wrap:wrap}
output{margin-left:auto;font-variant-numeric:tabular-nums}p{color:#c4cabe;line-height:1.5}
</style><main><h1>Pixel Capsule · Розгортання</h1>
<section><img id="panel" alt="Стан музичного плеєра"></section>
<input id="position" type="range" min="0" max="15" value="0" aria-label="Кадр">
<nav><button id="play">Відтворити</button>
<select id="width" aria-label="Ширина екрана"><option value="776">412 dp</option><option value="592">320 dp</option></select>
<select id="speed" aria-label="Швидкість"><option value="1">1×</option><option value="0.25">0.25×</option></select>
<output id="counter"></output></nav>
<p>Кадри Android Canvas із тестовою обкладинкою. Рухай повзунок, щоб роздивитися краї панелі, текст і кнопки. Це відтворення 16 розрахункових позицій за 250 мс. Воно не вимірює FPS телефона.</p>
</main><script>
const data=FRAME_DATA, el=id=>document.getElementById(id), slider=el('position');
let request=0;
function show(){
 const w=el('width').value;
 el('panel').width=w/2;
 el('panel').src=data[w][slider.value];
 el('counter').textContent=slider.value+' / 15';
}
function stop(){ cancelAnimationFrame(request); el('play').textContent='Відтворити';request=0 }
slider.oninput=()=>{stop();show()}; el('width').onchange=show;
el('play').onclick=()=>{
 if(request){stop();return}
 const start=performance.now(),speed=Number(el('speed').value);
 el('play').textContent='Пауза';
 function tick(t){
  const ms=Math.max(0,(t-start)*speed);
  slider.value=Math.round(ms<=250?ms*15/250:ms<=800?15:Math.max(0,1050-ms)*15/250);
  show();
  if(ms<1050)request=requestAnimationFrame(tick);else stop();
 }
 request=requestAnimationFrame(tick)
};
show();
</script></html>"""
(frames / "PixelCapsule-motion.html").write_text(page.replace("FRAME_DATA", json.dumps(images)), encoding="utf8")
