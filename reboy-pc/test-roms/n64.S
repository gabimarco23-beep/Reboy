// Amorce : la console en copie 4 Ko dans la mémoire de sa puce graphique et la lance de là (0xA4000040).
// Elle recopie le jeu de la cartouche vers la mémoire vive, puis l'y lance.
    .set noreorder
    .section .start, "ax"
    lui   $t0, 0xA460            // PI
1:  lw    $t1, 0x10($t0)
    andi  $t1, $t1, 3
    bnez  $t1, 1b
    li    $t1, 0x400
    sw    $t1, 0($t0)
    li    $t1, 0x10001000
    sw    $t1, 4($t0)
    li    $t1, 0xFFFF
    sw    $t1, 0xC($t0)
2:  lw    $t1, 0x10($t0)
    andi  $t1, $t1, 3
    bnez  $t1, 2b
    nop
    // Coprocesseur mathématique en marche, interruptions coupées
    li    $t1, 0x20000000
    mtc0  $t1, $12
    lui   $sp, 0x8020
    lui   $t1, 0x8000
    ori   $t1, $t1, 0x400
    jr    $t1
    nop
