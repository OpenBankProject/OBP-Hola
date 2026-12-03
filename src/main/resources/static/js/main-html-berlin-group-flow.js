function makePaymentBG(button) {
    let resultBox = $('#payment_details_bg_div');
    let creditorName = document.getElementById("creditor_name").value;
    let creditorIban = document.getElementById("creditor_iban").value;
    let debtorIban = document.getElementById("debtor_iban").value;
    let amount = document.getElementById("amount_of_money").value;
    let currency = document.getElementById("currency").value;
    const currentDate = new Date();
    const timestamp = currentDate.getTime();
    if (!creditorName) { // String value is false -> Empty string value including "", '' and ``.
        creditorName = "Empty"
    }
    if (!creditorIban) { // String value is false -> Empty string value including "", '' and ``.
        creditorIban = "Empty"
    }
    if (!debtorIban) { // String value is false -> Empty string value including "", '' and ``.
        debtorIban = "Empty"
    }
    if (!currency) { // String value is false -> Empty string value including "", '' and ``.
        currency = "EUR"
    }
    // A POST with the CSRF token: Hola only lodges a payment when its own page asks for it.
    $.ajax({
        url: '/initiate_payment_bg/' + creditorIban + "/" + creditorName + "/" + debtorIban + "/" + amount + "/" + currency,
        type: 'POST',
        dataType: 'json',
        headers: {'X-XSRF-TOKEN': csrfTokenFromCookie()}
    }).done(function (data) {
        // Redirect SCA approach: the bank answers with the page where the PSU authorises the payment,
        // and sends the PSU back to Hola's /bg-payment-return afterwards.
        let scaRedirect = data && data._links && data._links.scaRedirect && data._links.scaRedirect.href;
        if (typeof scaRedirect === 'string' && /^https?:\/\//.test(scaRedirect)) {
            resultBox.append($('<p id="bg_payment_sca_redirect">').text('Payment ' + data.paymentId
                + ' received. Taking you to your bank to authorise it: ' + scaRedirect));
            window.location.href = scaRedirect;
            return;
        }
        let zson = JSON.stringify(data, null, 2);
        let iconId = "result_copy_icon_" + creditorIban + button.id + timestamp;
        let resultBoxId = "result_box_" + creditorIban + button.id + timestamp;
        resultBox.append(`<div id=${iconId} style="cursor:pointer;" onclick="copyJsonResultToClipboard(this)" class="fa-solid fa-copy"></div><pre><div id=${resultBoxId}>${zson}</div></pre>`).append('<br>');
    }).fail(function (xhr) {
        renderObpError(resultBox, xhr);
    });
};
// Spring Security's CookieCsrfTokenRepository hands the page its token in the XSRF-TOKEN cookie.
function csrfTokenFromCookie() {
    let match = document.cookie.match(/(?:^|;\s*)XSRF-TOKEN=([^;]*)/);
    return match ? decodeURIComponent(match[1]) : '';
}
function clearMakePaymentBG(button) {
    let resultBox = $('#payment_details_bg_div');
    resultBox.empty();
};
// $.getJSON registers a success callback only, so a refusal is discarded and the box is left
// showing just its heading -- which reads as "this account has no detail" rather than "you were
// not allowed to see it". Every one of these calls is consent-governed and can legitimately be
// refused (OBP-20017 for a permission the consent does not declare, OBP-35005 for a consent that
// is not valid), so each needs a .fail(). renderObpError is shared with the UK flows.
function getAccountDetailsBG(button) {
    let resultBox = $(button).siblings('.account_detail_bg').empty().append('<h3>Account Detail:</h3>');
    let accountId = $(button).attr('account_id');
    $.getJSON('/account_bg/' + accountId, function (data) {
        let zson = JSON.stringify(data, null, 2);
        let iconId = "result_copy_icon_" + accountId + button.id;
        let resultBoxId = "result_box_" + accountId + button.id;
        resultBox.append(`<div id=${iconId} style="cursor:pointer;" onclick="copyJsonResultToClipboard(this)" class="fa-solid fa-copy"></div><pre><div id=${resultBoxId}>${zson}</div></pre>`).append('<br>');
    }).fail(function (xhr) {
        renderObpError(resultBox, xhr);
    });
};
function getBalancesBG(button) {
    let resultBox = $(button).siblings('.balances_bg').empty().append('<h3>Balance List:</h3>');
    let accountId = $(button).attr('account_id');
    $.getJSON('/balances_bg/account_id/' + accountId, function (data) {
        let zson = JSON.stringify(data, null, 2);
        let iconId = "result_copy_icon_" + accountId + button.id;
        let resultBoxId = "result_box_" + accountId + button.id;
        resultBox.append(`<div id=${iconId} style="cursor:pointer;" onclick="copyJsonResultToClipboard(this)" class="fa-solid fa-copy"></div><pre><div id=${resultBoxId}>${zson}</div></pre>`).append('<br>');
    }).fail(function (xhr) {
        renderObpError(resultBox, xhr);
    });
};
function getTransactionsBG(button) {
    let resultBox = $(button).siblings('.transactions_bg').empty().append('<h3>Transaction List:</h3>');
    let accountId = $(button).attr('account_id');
    $.getJSON('/transactions_bg/account_id/' + accountId, function (data) {
        let zson = JSON.stringify(data, null, 2);
        let iconId = "result_copy_icon_" + accountId + button.id;
        let resultBoxId = "result_box_"  + accountId + button.id;
        resultBox.append(`<div id=${iconId} style="cursor:pointer;" onclick="copyJsonResultToClipboard(this)" class="fa-solid fa-copy"></div><pre><div id=${resultBoxId}>${zson}</div></pre>`).append('<br>');
    }).fail(function (xhr) {
        renderObpError(resultBox, xhr);
    });
};
$(function () {
    $('#mtls_client_cert_info_bg').click(function () {
        $.getJSON('/mtls_client_cert_info', function (data) {
            const container = $('#mtls_client_cert_info_bg_div')
            let zson = JSON.stringify(data, null, 2);
            container.empty().append(`<pre>${zson}</pre>`).append('<br>');
        });
    });
    $('#get_accounts_bg').click(function () {
        $.getJSON("/account_bg", function (data) {
            const container = $('#account_list_bg').empty().append('<h1>Account List:</h1>');
            $.each(data.accounts, function (index, account) {
                let zson = JSON.stringify(account, null, 2);
                let iconId = "result_copy_icon_" + account['id'];
                let resultBoxId = "result_box_"  + account['id'];
                container.append(`
                <div>
                    <div id=${iconId} style="cursor:pointer;" onclick="copyJsonResultToClipboard(this)" class="fa-solid fa-copy"></div><pre><div id=${resultBoxId}>${zson}</div></pre><br>
                    <button onclick="getAccountDetailsBG(this)" id="get_account_detail_bg_${account['resourceId']}" class="btn btn-success" account_id="${account['resourceId']}" >Get Account detail</button>
                    <button onclick="getBalancesBG(this)" id="get_balances_bg_${account['resourceId']}" class="btn btn-warning" account_id="${account['resourceId']}" >Get Balances</button>
                    <button onclick="getTransactionsBG(this)" id="get_transactions_bg_${account['resourceId']}" class="btn btn-info" account_id="${account['resourceId']}" >Get Transactions</button>
                    <div class="account_detail_bg" style="margin-left: 50px;"></div>
                    <div class="balances_bg" style="margin-left: 50px;"></div>
                    <div class="transactions_bg" style="margin-left: 50px;"></div>
                    <hr>
                </div>
            `);
            });
        }).fail(function (xhr) {
            // $.getJSON only invokes the success callback above, so without this a refusal leaves
            // the Account List silently empty -- indistinguishable from "no accounts". The
            // controller passes OBP's status and body through verbatim, so renderObpError (shared
            // with the UK flows) shows the actual OBP code rather than a guess at the cause.
            renderObpError($('#account_list_bg').empty().append('<h1>Account List:</h1>'), xhr);
        });
    });
});