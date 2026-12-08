// assets/icon.png -> assets/icon.ico (electron-builder win 아이콘용)
const pngToIco = require('png-to-ico');
const fs = require('fs');
const path = require('path');
pngToIco(path.join(__dirname, 'assets', 'icon.png'))
  .then(buf => { fs.writeFileSync(path.join(__dirname, 'assets', 'icon.ico'), buf); console.log('icon.ico 생성 완료'); })
  .catch(err => { console.error(err); process.exit(1); });
