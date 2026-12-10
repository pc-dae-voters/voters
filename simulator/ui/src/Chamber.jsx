// The House of Commons drawing, the voters UI's js/chamber.js, which sets window.renderChamber
import { useEffect, useRef } from 'react';
import '@voters-js/chamber.js';

export default function Chamber({ parliament, highlight }) {
  const svg = useRef(null);
  useEffect(() => {
    if (svg.current && parliament) window.renderChamber(svg.current, parliament, { highlight });
  }, [parliament, highlight]);
  return <div className="chamber-wrap"><svg ref={svg} /></div>;
}
