# D'après celui de l'appli Android (emulator/RpgMakerFiles.kt).
# ReBoy: implements Input.gets / Input.text_input and Symbol *ex? lookup on mkxp-z libretro (RGSS1/2/3)
module Input
  @__reboy_text_mode = false
  @__reboy_prev_keys = {}
  REBOY_SCANCODE_MAP = {
    4 => ['a', 'A'], 5 => ['b', 'B'], 6 => ['c', 'C'], 7 => ['d', 'D'],
    8 => ['e', 'E'], 9 => ['f', 'F'], 10 => ['g', 'G'], 11 => ['h', 'H'],
    12 => ['i', 'I'], 13 => ['j', 'J'], 14 => ['k', 'K'], 15 => ['l', 'L'],
    16 => ['m', 'M'], 17 => ['n', 'N'], 18 => ['o', 'O'], 19 => ['p', 'P'],
    20 => ['q', 'Q'], 21 => ['r', 'R'], 22 => ['s', 'S'], 23 => ['t', 'T'],
    24 => ['u', 'U'], 25 => ['v', 'V'], 26 => ['w', 'W'], 27 => ['x', 'X'],
    28 => ['y', 'Y'], 29 => ['z', 'Z'],
    30 => ['1', '!'], 31 => ['2', '@'], 32 => ['3', '#'], 33 => ['4', '$'],
    34 => ['5', '%'], 35 => ['6', '^'], 36 => ['7', '&'], 37 => ['8', '*'],
    38 => ['9', '('], 39 => ['0', ')'],
    44 => [' ', ' '], 45 => ['-', '_'], 52 => ["'", '"'],
    54 => [',', '<'], 55 => ['.', '>']
  }.freeze

  # Touches clavier que mkxp-z alias par défaut sur les boutons manette (évite que A/B/X/L/R tapent des lettres)
  REBOY_JOYPAD_ALIAS_SCANCODES = {
    4 => :X,
    7 => :Z,
    20 => :L,
    22 => :Y,
    26 => :R,
    27 => :B,
    29 => :C,
    44 => :C
  }.freeze

  # Correspondance Symbol -> scancode SDL (mkxp-z libretro ignore les Symbols en RGSS1 / RPG Maker XP)
  REBOY_SYM_TO_SCANCODE = {
    A: 4, B: 5, C: 6, D: 7, E: 8, F: 9, G: 10, H: 11, I: 12, J: 13,
    K: 14, L: 15, M: 16, N: 17, O: 18, P: 19, Q: 20, R: 21, S: 22, T: 23,
    U: 24, V: 25, W: 26, X: 27, Y: 28, Z: 29,
    NUM_1: 30, NUM_2: 31, NUM_3: 32, NUM_4: 33, NUM_5: 34,
    NUM_6: 35, NUM_7: 36, NUM_8: 37, NUM_9: 38, NUM_0: 39,
    RETURN: 40, ENTER: 40,
    ESCAPE: 41, ESC: 41,
    BACKSPACE: 42,
    TAB: 43,
    SPACE: 44,
    MINUS: 45, EQUALS: 46,
    F1: 58, F2: 59, F3: 60, F4: 61, F5: 62, F6: 63,
    F7: 64, F8: 65, F9: 66, F10: 67, F11: 68, F12: 69,
    HOME: 74, PAGEUP: 75, DELETE: 76, END: 77, PAGEDOWN: 78,
    RIGHT: 79, LEFT: 80, DOWN: 81, UP: 82,
    KP_DIVIDE: 84, KP_MULTIPLY: 85, KP_MINUS: 86, KP_PLUS: 87, KP_ENTER: 88,
    LCTRL: 224, LSHIFT: 225, LALT: 226,
    RCTRL: 228, RSHIFT: 229, RALT: 230
  }.freeze

  # Codes de Windows employés par les vieux jeux -> scancode SDL : Entrée, Échap, Ctrl, Origine, Fin
  REBOY_WINDOWS_KEYS = { 13 => 40, 27 => 41, 17 => 224, 36 => 74, 35 => 77 }.freeze

  class << self
    alias_method :__reboy_orig_pressex?, :pressex? unless method_defined?(:__reboy_orig_pressex?)
    alias_method :__reboy_orig_triggerex?, :triggerex? unless method_defined?(:__reboy_orig_triggerex?)
    alias_method :__reboy_orig_repeatex?, :repeatex? unless method_defined?(:__reboy_orig_repeatex?)
    alias_method :__reboy_orig_releaseex?, :releaseex? unless method_defined?(:__reboy_orig_releaseex?)

    def __reboy_resolve_code(code)
      if code.is_a?(Symbol)
        REBOY_SYM_TO_SCANCODE[code] || REBOY_SYM_TO_SCANCODE[code.to_s.upcase.to_sym] || code
      elsif defined?(ReboyCompat) && ReboyCompat.old?
        REBOY_WINDOWS_KEYS[code] || code
      else
        code
      end
    end

    def pressex?(code)
      __reboy_orig_pressex?(__reboy_resolve_code(code))
    end

    def triggerex?(code)
      __reboy_orig_triggerex?(__reboy_resolve_code(code))
    end

    def repeatex?(code)
      __reboy_orig_repeatex?(__reboy_resolve_code(code))
    end

    def releaseex?(code)
      __reboy_orig_releaseex?(__reboy_resolve_code(code))
    end

    def text_input
      @__reboy_text_mode ? true : false
    end

    def text_input=(val)
      @__reboy_text_mode = val ? true : false
      @__reboy_auto = false
      # Lu par ReBoy PC, qui donne alors tout le clavier au jeu
      $stdout.puts("reboy:texte:#{@__reboy_text_mode ? 1 : 0}")
      $stdout.flush
      @__reboy_prev_keys = {}
    end

    # Des jeux lisent le texte sans l'annoncer : `gets` ouvre alors la saisie, refermée quand il n'est plus appelé.
    # Un jeu qui l'appelle sans arrêt, dès le début, garde ses touches.
    def reboy_frame
      @__reboy_silence = (@__reboy_silence || 0) + 1
      self.text_input = false if @__reboy_auto && @__reboy_silence > 10
    end

    def __reboy_key_down?(sc)
      __reboy_orig_pressex?(sc)
    rescue StandardError
      false
    end

    def __reboy_alias_button_down?(sc)
      btn_sym = REBOY_JOYPAD_ALIAS_SCANCODES[sc]
      return false unless btn_sym && const_defined?(btn_sym)
      press?(const_get(btn_sym))
    rescue StandardError
      false
    end

    def gets
      silence = @__reboy_silence || 0
      @__reboy_silence = 0
      unless @__reboy_text_mode
        return "" if silence < 30
        self.text_input = true
        @__reboy_auto = true
      end
      @__reboy_prev_keys ||= {}
      shift = __reboy_key_down?(225) || __reboy_key_down?(229)
      out = +""
      REBOY_SCANCODE_MAP.each do |sc, pair|
        down = __reboy_key_down?(sc) && !__reboy_alias_button_down?(sc)
        was_down = @__reboy_prev_keys[sc]
        if down && !was_down
          out << (shift ? pair[1] : pair[0])
        end
        @__reboy_prev_keys[sc] = down
      end
      out
    end
  end
end
