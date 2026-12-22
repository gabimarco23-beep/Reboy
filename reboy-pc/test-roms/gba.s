.arm
.section .start
.global _start
_start:
    b go
    .space 188
go: ldr sp, =0x03007F00
    ldr r0, =main
    bx r0
