/**
 * Le signe d'AethN : un seul trait qui se lit « A » (les deux premières jambes) puis « N » (les trois).
 * Le carré est un pixel de ReBoy, posé à la place de la barre du A.
 */
export function AethnMark() {
  return (
    <svg className="mark" viewBox="0 0 24 20" aria-hidden="true">
      <path d="M2.2 21 9.4 0 20.6 20V-1" fill="none" stroke="currentColor" strokeWidth="3.8" strokeMiterlimit="20" />
      <path className="mark-pixel" d="M7.4 14h4v4h-4z" />
    </svg>
  );
}
