import { useEffect, useState } from 'react';
import QRCode from 'qrcode';

/** Draws a QR code in the browser from the text given. Nothing is sent to any outside service. */
export function QrCode({ text, label, size = 200 }: { text: string; label: string; size?: number }) {
  const [url, setUrl] = useState(''); const [failed, setFailed] = useState(false);
  useEffect(() => {
    let live = true; setFailed(false);
    QRCode.toDataURL(text, { errorCorrectionLevel: 'M', margin: 2, width: size }).then((u) => { if (live) setUrl(u); }).catch(() => { if (live) { setUrl(''); setFailed(true); } });
    return () => { live = false; };
  }, [text, size]);
  if (failed) return <p className="muted">This is too long to show as a QR code. Use the text instead.</p>;
  return url ? <img src={url} width={size} height={size} alt={label} style={{ background: '#fff' }} /> : null;
}
