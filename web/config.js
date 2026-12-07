/* 고객 페이지 서버 설정. 배포할 때 GitHub Actions가 Secrets(PELI_SB_URL, PELI_SB_KEY)로 이 파일을 다시 씁니다.
   키가 없으면 QR 주소의 k= 값을 씁니다. */
window.DRAW_CFG = { url: 'https://zxehyxjjiruxgqkthotn.supabase.co', key: '' };
