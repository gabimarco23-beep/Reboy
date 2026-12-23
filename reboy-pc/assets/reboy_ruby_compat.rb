# ReBoy : fait tourner les jeux écrits pour le Ruby de RPG Maker (1.8 pour XP et VX, 1.9 pour VX Ace)
# avec celui du moteur (3.3). Lancé avant les scripts du jeu, qui sont déjà lus dans $RGSS_SCRIPTS ;
# les fichiers du jeu ne changent pas.

module ReboyCompat
  STARTERS = %w[when if elsif unless while until].freeze

  # Ruby 1.8 acceptait « when 1: » à la place de « when 1 then ».
  def self.fix_colons(source)
    source.lines.map { |l| l.include?(":") && l =~ /\b(?:when|if|elsif|unless|while|until)\b/ ? fix_line(l) : l }.join
  end

  def self.fix_line(line)
    out = +""
    depth = ternary = i = 0
    start = true    # début d'une instruction
    waiting = false # condition ouverte, dont on cherche les deux-points
    while i < line.length
      c = line[i]
      if c == '"' || c == "'"
        j = i + 1
        j += line[j] == "\\" ? 2 : 1 while j < line.length && line[j] != c
        out << line[i..j]
        i = j + 1
        start = false
        next
      end
      break if c == "#"
      if c =~ /[A-Za-z_]/
        word = line[i..-1][/\A\w+[?!]?/]
        # « x ? a : b » : le point d'interrogation collé à un mot en fait partie
        waiting, depth, ternary = true, 0, 0 if start && STARTERS.include?(word)
        start = word == "else" || word == "then" || word == "do" || word == "begin"
        out << word
        i += word.length
        next
      end
      case c
      when "(", "[", "{" then depth += 1
      when ")", "]", "}" then depth -= 1
      when "?" then ternary += 1 if line[i + 1] =~ /\s/
      when ";"
        start = true
        waiting = false
      when ":"
        if line[i + 1] == ":"
          out << "::"
          i += 2
          next
        elsif ternary > 0 && line[i + 1] =~ /\s/
          ternary -= 1
        elsif waiting && depth == 0 && (line[i + 1].nil? || line[i + 1] =~ /\s/)
          out << " then"
          waiting = false
          start = true
          i += 1
          next
        end
      end
      start = false if c !~ /[\s;]/
      out << c
      i += 1
    end
    out << line[i..-1].to_s
  end

  # Lignes refusées par Ruby, avec la raison ; vide si tout va bien.
  def self.errors(source)
    without_gc(source.bytesize) { RubyVM::InstructionSequence.compile(source) }
    []
  rescue SyntaxError => e
    found = e.message.scan(/^[^\n]*?:(\d+): ([^\n]*)/).map { |line, why| [line.to_i, why] }
    found.empty? ? [[0, e.message]] : found
  end

  # Le même programme, écrit comme Ruby le demande aujourd'hui ; nil s'il n'y a rien à changer ou si ça ne suffit pas.
  def self.modern(source)
    errors = errors(source)
    return if errors.empty?
    if errors.any? { |_, why| why.include?("unexpected ':'") }
      source = fix_colons(source)
      errors = errors(source)
    end
    # Certaines erreurs n'apparaissent qu'une fois les précédentes corrigées
    20.times do
      return source if errors.empty?
      lines = source.lines
      errors.each do |n, why|
        next if n < 1 || !lines[n - 1]
        case why
        when /Invalid retry/ # recommençait la boucle en cours
          lines[n - 1] = lines[n - 1].gsub(/\bretry\b/, "next")
        when /invalid multibyte escape/ # octet 0x80 à 0xFF dans une expression régulière
          lines[n - 1] = lines[n - 1].gsub(/\\x([89a-fA-F]\h)/) { "\\u00#{$1}" }
        end
      end
      fixed = lines.join
      break if fixed == source
      source = fixed
      errors = errors(source)
    end
    nil
  end

  # Dans les jeux écrits pour Ruby 1.8, « texte[0] » est un nombre. Vrai seulement dans leurs scripts, pas dans ceux du moteur.
  module Bytes
    refine String do
      def [](*args)
        args.length == 1 && args[0].is_a?(Integer) ? getbyte(args[0]) : super
      end

      def []=(*args)
        args.length == 2 && args[0].is_a?(Integer) && args[1].is_a?(Integer) ? setbyte(args[0], args[1] & 255) : super
      end
    end
  end

  # Résultats de la dernière recherche dans un texte
  MATCH = /\$~|\$[1-9&`'+]|\blast_match\b/

  # Corrections qui demandent de comprendre le programme, d'après l'arbre que Ruby en fait.
  # `bytes` : aussi les accès « texte[0] » (voir with_bytes).
  def self.rewrite(source, bytes)
    starts = [0]
    source.each_line { |l| starts << starts.last + l.bytesize }
    at = ->(line, column) { starts[line - 1] + column }
    raw = source.b
    edits = [] # [début, fin, texte], en octets
    # Une liste plutôt que des appels imbriqués : la pile du moteur est petite, et de longues suites de
    # « elsif » le faisaient planter.
    todo = [without_gc(source.bytesize) { RubyVM::AbstractSyntaxTree.parse(source) }]
    while (node = todo.pop)
      first = at.(node.first_lineno, node.first_column)
      last = at.(node.last_lineno, node.last_column)
      case node.type
      when :ITER
        # `proc` valait `lambda` : « return » y quittait le bloc. Les valeurs en trop étaient ignorées.
        if node.children[0].type == :FCALL && node.children[0].children[0] == :proc && returns?(node.children[1])
          head = raw.byteslice(first, last - first)[/\Aproc\s*(?:\{|do\b)\s*(?:\|[^|]*\|)?/m]
          if head
            fixed = head.sub("proc", "lambda")
            if !fixed.end_with?("|")
              fixed << "|*|"
            elsif !fixed.match?(/[*&]/)
              fixed = "#{fixed.chop}#{"," unless fixed.match?(/\|\s*\|\z/)}*|"
            end
            edits << [first, first + head.bytesize, fixed]
          end
        end
      when :OPCALL
        left, name, right = node.children
        value = right&.children&.first
        if value.is_a?(RubyVM::AbstractSyntaxTree::Node) && index?(left)
          from = at.(value.first_lineno, value.first_column)
          to = at.(value.last_lineno, value.last_column)
          if raw.getbyte(from) == 63 && %i[== !=].include?(name) # « ?a » était aussi un nombre
            edits << [to, to, ".ord"]
            byte_access(left, at, raw, edits) if bytes
          elsif bytes && value.type == :LIT && value.children[0].is_a?(Integer)
            byte_access(left, at, raw, edits)
          end
        end
      when :CALL
        byte_access(node, at, raw, edits) if bytes && index?(node) && number?(node.children[2].children[0])
      end
      node.children.each { |c| todo << c if c.is_a?(RubyVM::AbstractSyntaxTree::Node) }
    end
    edits.uniq.sort_by { |from, to, _| [from, to] }.reverse_each { |from, to, text| raw[from...to] = text.b }
    raw.force_encoding(source.encoding)
  rescue SyntaxError # le moteur dira lui-même ce qui ne va pas
    source
  end

  # « x[y] » avec une seule valeur
  def self.index?(node)
    node.is_a?(RubyVM::AbstractSyntaxTree::Node) && node.type == :CALL && node.children[1] == :[] &&
      node.children[2]&.type == :LIST && node.children[2].children.length == 2
  end

  # Peut être un nombre, et n'est sûrement pas un motif de recherche, qui doit garder le vrai « [] ».
  def self.number?(node)
    case node.type
    when :LIT then node.children[0].is_a?(Integer)
    when :LVAR, :DVAR, :IVAR, :GVAR then !node.children[0].match?(/reg|exp|pattern|motif|\A@?re?\z/i)
    when :OPCALL then %i[+ - * / % & | ^ << >>].include?(node.children[1])
    end
  end

  # « x[y] » devient « x.reboy_at(y) »
  def self.byte_access(node, at, raw, edits)
    open = at.(node.children[0].last_lineno, node.children[0].last_column)
    close = at.(node.last_lineno, node.last_column) - 1
    return unless raw.getbyte(open) == 91 && raw.getbyte(close) == 93
    edits << [open, open + 1, ".reboy_at("] << [close, close + 1, ")"]
  end

  # Le bloc contient un « return » qui le concerne.
  def self.returns?(block)
    todo = [block]
    while (node = todo.pop)
      return true if node.type == :RETURN
      next if %i[DEFN DEFS LAMBDA CLASS MODULE SCLASS].include?(node.type)
      next if node.type == :ITER && node.children[0].type == :FCALL && %i[proc lambda].include?(node.children[0].children[0])
      node.children.each { |c| todo << c if c.is_a?(RubyVM::AbstractSyntaxTree::Node) }
    end
    false
  end

  def self.with_bytes(source)
    # « texte[/motif/] » écrit en Ruby ne peut pas donner ces résultats au jeu : le vrai « [] » est alors gardé,
    # et seuls les accès par un nombre, une variable ou un calcul passent par `reboy_at`.
    search = source.match?(MATCH)
    source = rewrite(source, search)
    return source if search
    source = source.gsub(/^[ \t]*when[ \t]+\?.*$/) { |l| l.gsub(/([ \t,])(\?(?:\\.|[^\s\\]))(?=[\s,]|$)/) { "#{$1}#{$2}, #{$2}.ord" } }
    # Sur la première ligne, pour que les numéros des erreurs restent justes
    "using ReboyCompat::Bytes;#{"\n" if source.start_with?("=begin")}#{source}"
  end

  # Le jeu a été écrit pour Ruby 1.8.
  def self.old?
    @old ? true : false
  end

  # Scripts déjà convertis lors d'un lancement précédent, gardés avec les sauvegardes de ReBoy.
  CACHE = "/Save/reboy_scripts.bin"

  def self.run
    return unless $RGSS_SCRIPTS.is_a?(Array)
    scripts = $RGSS_SCRIPTS.select { |s| s.is_a?(Array) && s[3].is_a?(String) }
    # Change avec le jeu comme avec ce fichier
    key = scripts.inject(Zlib.crc32(File.binread(__FILE__))) { |crc, s| Zlib.crc32(s[3], crc) }
    saved = Marshal.load(File.binread(CACHE)) rescue nil
    if saved.is_a?(Array) && saved[0] == key && saved[2].length == scripts.length
      @old = saved[1]
      scripts.zip(saved[2]) { |s, (code, bytes)| s[3], s[4] = code, bytes }
      return
    end
    convert(scripts)
    return unless @changed
    File.binwrite(CACHE, Marshal.dump([key, @old, scripts.map { |s| [s[3], s[4]] }])) rescue nil
  end

  def self.convert(scripts)
    old = false
    @changed = false
    scripts.each do |s|
      # Textes écrits avec l'encodage de Windows
      s[3] = s[3].dup.force_encoding("Windows-1252").encode("UTF-8", invalid: :replace, undef: :replace) unless s[3].valid_encoding?
      old ||= s[3].match?(/\balias\s+getbyte\s+\[\]/)
      next unless s[3].match?(/\b(?:when|if|elsif|unless|while|until)\b.*:\s|\bretry\b|\\x[89a-fA-F]\h/)
      # Un script que Ruby comprend déjà n'est jamais modifié
      next unless (fixed = modern(s[3]))
      s[3] = fixed
      old = @changed = true
      $stdout.puts("ReBoy : syntaxe Ruby 1.8 adaptée dans #{s[1]}")
    end
    # RPG Maker VX Ace, seul à définir RGSS_VERSION, utilisait déjà Ruby 1.9
    return if !old || Object.const_defined?(:RGSS_VERSION)
    @old = @changed = true
    scripts.each do |s|
      source = with_bytes(s[3])
      source = s[3] unless errors(source).empty?
      s[4] = source
      s[3] = "ReboyCompat.launch(#{$RGSS_SCRIPTS.index { |x| x.equal?(s) }}, __FILE__)"
    end
  end

  # Lance un script converti. « using » n'est permis que dans un programme principal, ce que n'est pas l'endroit où
  # le moteur lance les scripts. Chacun a le sien : la conversion ne déborde pas sur les suivants.
  def self.launch(index, name)
    source = $RGSS_SCRIPTS[index][4]
    without_gc(source.bytesize) { RubyVM::InstructionSequence.compile(source, name, name) }.eval
  end

  # Nettoyer la mémoire au milieu d'un programme très imbriqué déborde la petite pile du moteur, qui plante.
  # Elle est donc nettoyée avant, de temps en temps (`size` : longueur du programme).
  def self.without_gc(size)
    @unclean = (@unclean || 0) + size
    if @unclean > 500_000
      GC.start
      @unclean = size
    end
    GC.disable
    yield
  ensure
    GC.enable
  end
end

verbose = $VERBOSE
$VERBOSE = nil # les avertissements de chaque script n'intéressent personne
begin
  ReboyCompat.run
ensure
  $VERBOSE = verbose
end

# Dossier temporaire de Windows : ici celui du jeu, dont les écritures vont dans les sauvegardes de ReBoy
ENV["TEMP"] ||= "."
ENV["TMP"] ||= "."

# Des jeux ajoutent à Ruby 1.8 ces méthodes, qui existent maintenant, avec un résultat devenu faux : elles sont gardées.
class String
  def reboy_at(i); i.is_a?(Integer) ? getbyte(i) : self[i]; end

  REBOY_KEPT = %i[getbyte setbyte bytesize].to_h { |m| [m, instance_method(m)] }.freeze
  private_constant :REBOY_KEPT

  def self.method_added(name)
    return if @reboy_restoring || !REBOY_KEPT.key?(name)
    @reboy_restoring = true
    define_method(name, REBOY_KEPT[name])
    @reboy_restoring = false
  end
end

# Ce que Ruby a retiré depuis

Fixnum = Integer unless Object.const_defined?(:Fixnum)
Bignum = Integer unless Object.const_defined?(:Bignum)

[File, Dir, FileTest].each do |c|
  c.singleton_class.send(:define_method, :exists?) { |path| exist?(path) } unless c.respond_to?(:exists?)
end

class Object
  def reboy_at(i); self[i]; end
  [Array, Hash].each { |c| c.alias_method(:reboy_at, :[]) } # plus rapide
  %i[taint untaint trust untrust].each { |m| define_method(m) { self } unless method_defined?(m) }
  %i[tainted? untrusted?].each { |m| define_method(m) { false } unless method_defined?(m) }
  define_method(:=~) { |_| nil } unless method_defined?(:=~)
end

class Array
  def nitems; count { |x| !x.nil? }; end unless method_defined?(:nitems)
  alias_method :choice, :sample unless method_defined?(:choice)
  def indexes(*i); values_at(*i); end unless method_defined?(:indexes)
  alias_method :indices, :indexes unless method_defined?(:indices)
end

class Hash
  def indexes(*k); values_at(*k); end unless method_defined?(:indexes)
  alias_method :indices, :indexes unless method_defined?(:indices)
end

class String
  alias_method :each, :each_line unless method_defined?(:each)
end

class Thread
  class << self
    attr_accessor :critical unless method_defined?(:critical)
  end
end

# Écran des jeux RPG Maker XP et VX

module Graphics
  class << self
    alias_method :reboy_update, :update
    alias_method :reboy_width, :width
    alias_method :reboy_height, :height
    alias_method :reboy_resize, :resize_screen
    alias_method :reboy_snap, :snap_to_bitmap

    def update(*args)
      Input.reboy_frame if Input.respond_to?(:reboy_frame)
      reboy_fit unless Object.const_defined?(:RGSS_VERSION)
      reboy_update(*args)
    end

    # Beaucoup de jeux XP dessinent en 512x384 et réduisent la fenêtre avec Windows, que le moteur n'a pas :
    # l'image resterait dans un coin des 640x480 d'origine.
    def reboy_fit
      return if @reboy_fitted
      return @reboy_fitted = true if reboy_width != 640 || reboy_height != 480 # le jeu a choisi lui-même
      w, h = width, height
      return if !w.is_a?(Integer) || !h.is_a?(Integer) || (w == 640 && h == 480)
      @reboy_fitted = true
      reboy_resize(w, h) if w.between?(160, 1920) && h.between?(120, 1440)
    end

    # Des jeux la remplacent par une capture de la fenêtre avec Windows, qui serait vide ici.
    def singleton_method_added(name)
      return if name != :snap_to_bitmap || @reboy_restoring || !ReboyCompat.old?
      @reboy_restoring = true
      singleton_class.alias_method(:snap_to_bitmap, :reboy_snap)
      @reboy_restoring = false
    end
  end
end
