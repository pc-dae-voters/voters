// The chat panel, the voters UI's js/chat.js, which sets window.mountChat: shown to users with READ in the chat scope,
// when the chat service says it's available, see go/internal/chat. It's mounted again only when the user changes
import { useEffect, useRef } from 'react';
import '@voters-js/chat.js';
import { token } from './api.js';

export default function Chat({ user, onSignedOut }) {
  const signedOut = useRef(onSignedOut);
  signedOut.current = onSignedOut;
  useEffect(() => {
    const chat = window.mountChat({ token: token.get, user, onSignedOut: detail => signedOut.current(detail) });
    return () => chat.destroy();
  }, [user]);
  return null;
}
