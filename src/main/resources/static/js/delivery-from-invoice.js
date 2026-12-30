// "Utwórz dostawę z faktury" (deliveries/from-invoice/lines.html). Every field of the panel posts without this script;
// it adds what only a script can: a line that becomes a product opens the product dialog, where the product is picked
// from a catalog or its EAN and manufacturer code are typed (the line's own fields for them are hidden and the line
// shows what was chosen), a typed EAN is looked up for its name and manufacturer code, a line whose product waits for
// orders at the supplier says so, the hints and the VAT multiplier follow the chosen supplier, and the values and
// totals follow what is typed.
(function () {
    'use strict';

    var form = document.querySelector('form[data-cl-invoice-delivery]');
    if (!form) {
        return;
    }
    var lines = Array.prototype.slice.call(form.querySelectorAll('[data-cl-invoice-line]'));
    var waiting = {};
    try {
        waiting = JSON.parse(form.getAttribute('data-waiting') || '{}');
    } catch (e) {
        waiting = {};
    }

    function part(line, name) {
        return line.querySelector('[data-cl-' + name + ']');
    }

    function formatAmount(value) {
        var parts = Math.abs(value).toFixed(2).split('.');
        parts[0] = parts[0].replace(/\B(?=(\d{3})+(?!\d))/g, '\u00a0');
        return (value < 0 ? '\u2212' : '') + parts.join(',');
    }

    function number(input) {
        var value = parseFloat(String(input.value).replace(',', '.'));
        return isFinite(value) ? value : 0;
    }

    // the server's rule for an EAN: 8 to 14 digits once every space is gone
    function digits(value) {
        var cleaned = String(value || '').replace(/\s/g, '');
        return /^[0-9]{8,14}$/.test(cleaned) ? cleaned : null;
    }

    // the server unifies EANs by dropping leading zeros down to 13 digits or fewer; the hint map is keyed that way,
    // so both spellings are tried
    function waitingFor(ean) {
        if (!ean) {
            return 0;
        }
        return waiting[ean] || waiting[ean.replace(/^0+/, '')] || waiting[('00000000000000' + ean).slice(-13)]
            || waiting[('00000000000000' + ean).slice(-14)] || 0;
    }

    function syncLine(line) {
        var role = part(line, 'line-role').value;
        var product = part(line, 'line-product');
        product.hidden = role !== 'PRODUCT';
        var skipped = role === 'SKIP';
        part(line, 'line-qty').readOnly = skipped;
        part(line, 'line-cost').readOnly = skipped;
        var value = number(part(line, 'line-qty')) * number(part(line, 'line-cost'));
        part(line, 'line-value').textContent = skipped || role === '' ? '\u2014' : formatAmount(value);

        var hint = part(line, 'line-waiting');
        var pieces = role === 'PRODUCT' ? waitingFor(digits(part(line, 'line-ean').value)) : 0;
        hint.hidden = pieces === 0;
        hint.textContent = pieces === 0 ? '' : form.getAttribute('data-waiting-text').replace('{0}', pieces);

        var ean = part(line, 'line-ean').value.trim();
        var code = part(line, 'line-mfn').value.trim();
        var named = ean !== '' || code !== '';
        var codes = part(line, 'line-codes');
        codes.hidden = !named;
        codes.textContent = named
            ? form.getAttribute('data-codes-text').replace('{0}', ean || '\u2014').replace('{1}', code || '\u2014') : '';
        part(line, 'line-product-name').textContent = part(line, 'line-name').value
            || (named ? '' : form.getAttribute('data-none-text'));
        var opener = line.querySelector('[data-cl-dialog-open]');
        part(opener, 'pick-text').textContent = opener.getAttribute(named ? 'data-change-text' : 'data-pick-text');
    }

    function syncSummary() {
        var products = 0, pieces = 0, shipping = 0, payment = 0, net = 0, undecided = 0, counted = 0;
        lines.forEach(function (line) {
            var role = part(line, 'line-role').value;
            var qty = number(part(line, 'line-qty'));
            var value = qty * number(part(line, 'line-cost'));
            if (role === 'PRODUCT') {
                products++;
                pieces += qty;
                net += value;
            } else if (role === 'SHIPPING') {
                shipping += value;
            } else if (role === 'PAYMENT') {
                payment += value;
            } else if (role === '') {
                undecided++;
            }
            if (role !== '' && role !== 'SKIP') {
                counted += qty;
            }
        });
        var summary = form.querySelector('[data-cl-summary]');
        summary.hidden = false;
        summary.querySelector('[data-cl-sum-products]').textContent = products;
        summary.querySelector('[data-cl-sum-pieces]').textContent = pieces;
        summary.querySelector('[data-cl-sum-shipping]').textContent = formatAmount(shipping);
        summary.querySelector('[data-cl-sum-payment]').textContent = formatAmount(payment);
        summary.querySelector('[data-cl-sum-undecided]').textContent = undecided;
        summary.querySelector('[data-cl-sum-net]').textContent = formatAmount(net + shipping + payment);
        syncDifference(summary, net + shipping + payment, undecided, counted);
    }

    // How far the delivery is from the invoice it is made from: a skipped discount or a fractional quantity changes the
    // value unseen. Only shown once every line has its decision, and a difference the rounding of the prices explains
    // gets no warning. It never stops the save.
    function syncDifference(summary, net, undecided, counted) {
        var field = summary.querySelector('[data-cl-sum-difference]');
        if (!field) {
            return;
        }
        var difference = Math.round((net - Number(summary.getAttribute('data-invoice-net'))) * 100) / 100;
        var rounding = Number(summary.getAttribute('data-invoice-rounding')) * counted + 0.005;
        var note = form.querySelector('[data-cl-difference-note]');
        var reported = undecided === 0 && Math.abs(difference) > rounding;
        field.textContent = undecided > 0 ? '\u2014' : (difference > 0 ? '+' : '') + formatAmount(difference);
        note.hidden = !reported;
        note.textContent = reported
            ? note.getAttribute(difference > 0 ? 'data-higher' : 'data-lower').replace('{0}', formatAmount(Math.abs(difference)))
            : '';
    }

    function sync(line) {
        syncLine(line);
        syncSummary();
    }

    // The supplier is chosen here, after the invoice: what waits for orders is a supplier's, and so is the VAT
    // multiplier a delivery starts with. A multiplier the operator changed is theirs and stays.
    var supplier = form.querySelector('#supplier');
    var customSupplier = form.querySelector('#supplier-custom');
    var tax = form.querySelector('#tax');
    var supplierTax = form.getAttribute('data-supplier-tax');
    var supplierRequest = 0;

    function applySupplier(hints) {
        waiting = hints.waiting || {};
        if (hints.tax && Number(tax.value) === Number(supplierTax)) {
            tax.value = hints.tax;
        }
        supplierTax = hints.tax || supplierTax;
        lines.forEach(syncLine);
    }

    // The warning about a delivery with the same order number names one supplier and one number. With another of either
    // it may no longer be true, and the save asks again when it is. The error of a refused save goes with it.
    function dropSameNumber() {
        var warning = form.querySelector('[data-cl-same-number]');
        var error = document.querySelector('[data-cl-error-summary] a[href="#confirmedDeliveryId"]');
        if (warning) {
            warning.remove();
        }
        if (error) {
            var summary = error.closest('[data-cl-error-summary]');
            error.closest('li').remove();
            if (!summary.querySelector('li')) {
                summary.remove();
            }
        }
    }

    form.querySelector('#externalDeliveryId').addEventListener('input', dropSameNumber);

    function supplierChanged() {
        dropSameNumber();
        // the note that the page suggested the supplier is no longer true of one the operator chose
        var help = form.querySelector('[data-cl-supplier-help]');
        help.textContent = help.getAttribute('data-help');
        var request = ++supplierRequest;
        var query = '?supplier=' + encodeURIComponent(supplier.value)
            + '&customSupplier=' + encodeURIComponent(customSupplier ? customSupplier.value : '');
        fetch(form.getAttribute('data-supplier-url') + query, {credentials: 'same-origin'})
            .then(function (response) {
                return response.ok ? response.json() : {};
            })
            .catch(function () {
                return {};
            })
            .then(function (hints) {
                if (request === supplierRequest) {
                    applySupplier(hints);
                }
            });
    }

    supplier.addEventListener('change', supplierChanged);
    if (customSupplier) {
        customSupplier.addEventListener('change', supplierChanged);
    }

    lines.forEach(function (line) {
        var opener = line.querySelector('[data-cl-dialog-open]');
        opener.hidden = false;
        line.querySelectorAll('[data-cl-line-typed]').forEach(function (field) {
            field.hidden = true;
        });
        part(line, 'line-role').addEventListener('change', function () {
            sync(line);
            // a line that just became a product has none yet: ask for it at once
            if (part(line, 'line-role').value === 'PRODUCT' && part(line, 'line-ean').value.trim() === '') {
                opener.click();
            }
        });
        ['line-qty', 'line-cost'].forEach(function (name) {
            part(line, name).addEventListener('input', function () {
                sync(line);
            });
        });
        syncLine(line);
    });
    syncSummary();

    // The EAN and code fields are hidden, so an error of one of them leads to the button that opens the dialog.
    document.addEventListener('click', function (event) {
        var link = event.target.closest ? event.target.closest('[data-cl-error-summary] a[href^="#line-"]') : null;
        var field = link ? document.getElementById(link.getAttribute('href').slice(1)) : null;
        if (field && field.closest('[data-cl-line-typed]')) {
            event.preventDefault();
            var opener = field.closest('[data-cl-invoice-line]').querySelector('[data-cl-dialog-open]');
            opener.scrollIntoView({block: 'center'});
            opener.focus();
        }
    });

    // The product dialog: one for the page, filled for the line whose button opened it. Its EAN and code fields are what
    // the line gets; a catalog product only fills them.

    var dialog = document.getElementById('product-dialog');
    var catalog = dialog.querySelector('[data-cl-pick-catalog]');
    var category = dialog.querySelector('[data-cl-pick-category]');
    var search = dialog.querySelector('[data-cl-pick-search]');
    var rows = dialog.querySelector('[data-cl-pick-rows]');
    var submit = dialog.querySelector('[data-cl-pick-submit]');
    var pickEan = dialog.querySelector('[data-cl-pick-ean]');
    var pickMfn = dialog.querySelector('[data-cl-pick-mfn]');
    var pickName = dialog.querySelector('[data-cl-pick-name]');
    var productName = '';
    var cache = {};
    var data = [];
    var chosen = null;
    var target = null;

    function load(catalogId, done) {
        if (!catalogId) {
            data = [];
            done();
            return;
        }
        if (cache[catalogId]) {
            data = cache[catalogId];
            done();
            return;
        }
        fetch(catalog.getAttribute('data-url') + '?catalogId=' + encodeURIComponent(catalogId), {credentials: 'same-origin'})
            .then(function (response) {
                return response.ok ? response.json() : [];
            })
            .catch(function () {
                return [];
            })
            .then(function (loaded) {
                cache[catalogId] = loaded;
                data = loaded;
                done();
            });
    }

    function cell(row, text, className) {
        var td = document.createElement('td');
        if (className) {
            td.className = className;
        }
        td.textContent = text || '';
        row.appendChild(td);
    }

    function showName(name, note) {
        productName = name || '';
        pickName.textContent = name || note || '';
    }

    function syncSubmit() {
        submit.disabled = !digits(pickEan.value) || pickMfn.value.trim() === '';
    }

    // A manufacturer code the dialog filled in (from the catalog or the lookup) belongs to that product and goes with
    // it; one the operator typed is theirs and stays whatever the EAN becomes.
    function fillCode(code) {
        pickMfn.value = code || '';
        pickMfn.setAttribute('data-filled', 'true');
    }

    function choose(product) {
        chosen = product;
        if (product) {
            pickEan.value = product.ean || '';
            fillCode(product.mfn);
            showName(product.name);
        }
        syncSubmit();
    }

    // A typed EAN: what is known about it gives the name, and the manufacturer code only when the operator left it
    // empty, since the supplier's own code is theirs to type. An EAN nothing is known about needs the code typed.
    function lookUp() {
        var ean = digits(pickEan.value);
        if (!ean) {
            return;
        }
        fetch(form.getAttribute('data-lookup-url') + '?ean=' + encodeURIComponent(ean), {credentials: 'same-origin'})
            .then(function (response) {
                return response.ok ? response.json() : {known: false};
            })
            .catch(function () {
                return {known: false};
            })
            .then(function (found) {
                if (digits(pickEan.value) !== ean || chosen) {
                    return;
                }
                if (!found.known) {
                    showName('', form.getAttribute('data-unknown-text'));
                    return;
                }
                showName(found.name);
                if (pickMfn.value.trim() === '' && found.mfn) {
                    fillCode(found.mfn);
                }
                syncSubmit();
            });
    }

    // Runs as the EAN is typed, not after the lookup: a dialog confirmed before the answer must not carry the name and
    // code of the product it named before.
    pickEan.addEventListener('input', function () {
        if (chosen) {
            chosen = null;
            renderTable();
        }
        showName('');
        if (pickMfn.getAttribute('data-filled') === 'true') {
            pickMfn.value = '';
            pickMfn.removeAttribute('data-filled');
        }
        syncSubmit();
    });
    pickEan.addEventListener('change', lookUp);
    pickMfn.addEventListener('input', function () {
        pickMfn.removeAttribute('data-filled');
        syncSubmit();
    });

    function renderTable() {
        var term = search.value.trim().toLowerCase();
        var shown = data.filter(function (p) {
            return (!category.value || p.category === category.value)
                && (!term || [p.name, p.ean, p.mfn].some(function (value) {
                    return (value || '').toLowerCase().indexOf(term) >= 0;
                }));
        });
        rows.replaceChildren();
        shown.forEach(function (p) {
            var row = document.createElement('tr');
            row.classList.toggle('is-selected', p === chosen);
            var check = document.createElement('td');
            check.className = 'cl-table-check';
            var radio = document.createElement('input');
            radio.type = 'radio';
            radio.name = 'pick-product';
            radio.className = 'cl-check-input';
            radio.checked = p === chosen;
            radio.setAttribute('aria-label', p.name || p.ean);
            check.appendChild(radio);
            row.appendChild(check);
            cell(row, p.name);
            cell(row, p.ean, 'cl-table-code');
            cell(row, p.mfn, 'cl-table-code');
            row.addEventListener('click', function () {
                choose(p);
                renderTable();
            });
            rows.appendChild(row);
        });
        dialog.querySelector('[data-cl-pick-none]').hidden = shown.length > 0;
    }

    function refreshCategories() {
        var values = data.map(function (p) {
            return p.category;
        }).filter(function (value, index, all) {
            return value && all.indexOf(value) === index;
        });
        category.replaceChildren(new Option(category.getAttribute('data-placeholder'), ''));
        values.forEach(function (value) {
            category.appendChild(new Option(value, value));
        });
        renderTable();
    }

    dialog.addEventListener('cl:dialog-open', function (event) {
        target = lines[Number(event.detail.trigger.getAttribute('data-line'))];
        dialog.querySelector('[data-cl-pick-line]').textContent = part(target, 'invoice-name').textContent;
        search.value = '';
        choose(null);
        pickEan.value = part(target, 'line-ean').value.trim();
        pickMfn.value = part(target, 'line-mfn').value.trim();
        // a code the dialog filled in for this line before still goes away with its EAN when the dialog is opened again
        if (part(target, 'line-mfn').getAttribute('data-filled') === 'true') {
            pickMfn.setAttribute('data-filled', 'true');
        } else {
            pickMfn.removeAttribute('data-filled');
        }
        showName(part(target, 'line-name').value);
        syncSubmit();
        if (!catalog.value && catalog.options.length === 2) {
            catalog.selectedIndex = 1;
        }
        load(catalog.value, refreshCategories);
    });
    catalog.addEventListener('change', function () {
        choose(null);
        load(catalog.value, refreshCategories);
    });
    category.addEventListener('change', renderTable);
    search.addEventListener('input', renderTable);
    search.addEventListener('keydown', function (event) {
        if (event.key === 'Enter') {
            event.preventDefault();
        }
    });
    dialog.querySelector('form').addEventListener('submit', function (event) {
        if (!target || !digits(pickEan.value) || pickMfn.value.trim() === '') {
            event.preventDefault();
            return;
        }
        part(target, 'line-role').value = 'PRODUCT';
        part(target, 'line-ean').value = digits(pickEan.value);
        part(target, 'line-mfn').value = pickMfn.value.trim();
        part(target, 'line-mfn').setAttribute('data-filled', pickMfn.getAttribute('data-filled') || 'false');
        part(target, 'line-name').value = productName;
        sync(target);
    });
})();
